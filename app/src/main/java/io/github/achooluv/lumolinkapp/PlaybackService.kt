package io.github.achooluv.lumolinkapp

import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionResult
import io.github.achooluv.lumolinkapp.data.CredentialsHelper
import io.github.achooluv.lumolinkapp.data.DavEntry
import io.github.achooluv.lumolinkapp.data.DavServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val binder = LocalBinder()
    private lateinit var session: MediaSession
    internal lateinit var player: ExoPlayer
        private set
    private var allowPlayback = false
    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS).build()

    internal inner class LocalBinder : Binder() {
        val service: PlaybackService get() = this@PlaybackService
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val sessionActivity = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(sessionActivity)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    // The app sets media through its local binder. System controllers can control that media.
                    val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .remove(Player.COMMAND_SET_MEDIA_ITEM).remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailablePlayerCommands(commands).build()
                }

                @Suppress("DEPRECATION")
                override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int {
                    return if (playerCommand == Player.COMMAND_PLAY_PAUSE && !allowPlayback && !player.playWhenReady)
                        SessionResult.RESULT_ERROR_INVALID_STATE else SessionResult.RESULT_SUCCESS
                }
            }).build()
        addSession(session)
    }

    override fun onBind(intent: Intent?): IBinder? = if (intent?.action == LOCAL_BIND) binder else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    // The bound Activity, including its PiP window, owns playback visibility.
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) = Unit

    internal fun updatePlaybackPolicy(visible: Boolean) {
        allowPlayback = visible
        if (!allowPlayback) player.pause()
    }

    internal fun play(server: DavServer, entry: DavEntry) {
        val origin = server.baseUrl.toHttpUrl()
        val authorization = CredentialsHelper.basic(server.username, server.password)
        val client = http.newBuilder().addNetworkInterceptor { chain ->
            val request = chain.request()
            val target = request.url
            val sameOrigin = target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port
            chain.proceed(if (sameOrigin) request.newBuilder().header("Authorization", authorization).build()
                else request.newBuilder().removeHeader("Authorization").build())
        }.build()
        val item = MediaItem.Builder().setMediaId(entry.url).setUri(entry.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(entry.name).setArtist(server.name).build())
            .build()
        player.setMediaSource(DefaultMediaSourceFactory(OkHttpDataSource.Factory(client)).createMediaSource(item))
        player.playWhenReady = allowPlayback
        player.prepare()
    }

    internal fun clearPlayback() {
        allowPlayback = false
        player.stop()
        player.clearMediaItems()
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        clearPlayback()
    }

    override fun onDestroy() {
        removeSession(session)
        session.release()
        player.release()
        super.onDestroy()
    }

    companion object {
        internal const val LOCAL_BIND = "io.github.achooluv.lumolinkapp.BIND_PLAYBACK"
    }
}

internal data class PlaybackScreen(
    val entry: DavEntry,
    val siblings: List<DavEntry>,
    val player: Player? = null,
    val failed: Boolean = false,
)

internal class PlaybackConnection(private val context: Context) {
    private val mutable = MutableStateFlow<PlaybackScreen?>(null)
    val screen = mutable.asStateFlow()
    private var server: DavServer? = null
    private var visible = false
    private var service: PlaybackService? = null
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val state = mutable.value ?: return
            val active = server ?: return
            val playback = (binder as PlaybackService.LocalBinder).service
            service = playback
            syncVisibility()
            playback.play(active, state.entry)
            mutable.value = state.copy(player = playback.player, failed = false)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            mutable.value = mutable.value?.copy(player = null, failed = true)
        }
    }

    fun open(server: DavServer, entry: DavEntry, siblings: List<DavEntry>) {
        close()
        this.server = server
        mutable.value = PlaybackScreen(entry, siblings)
        bind()
    }

    fun select(entry: DavEntry) {
        val state = mutable.value ?: return
        val active = server ?: return
        if (entry == state.entry || entry !in state.siblings) return
        service?.play(active, entry)
        mutable.value = state.copy(entry = entry)
    }

    fun retry() {
        val state = mutable.value ?: return
        val active = server ?: return
        val playback = service
        if (playback != null) playback.play(active, state.entry)
        else {
            if (bound) context.unbindService(connection)
            bound = false
            mutable.value = state.copy(failed = false)
            bind()
        }
    }

    fun setVisible(visible: Boolean) {
        this.visible = visible
        syncVisibility()
    }

    private fun syncVisibility() {
        service?.updatePlaybackPolicy(visible)
    }

    private fun bind() {
        val intent = Intent(context, PlaybackService::class.java).setAction(PlaybackService.LOCAL_BIND)
        bound = context.bindService(intent, connection, Service.BIND_AUTO_CREATE)
        if (!bound) mutable.value = mutable.value?.copy(failed = true)
    }

    fun close() {
        service?.clearPlayback()
        service = null
        if (bound) context.unbindService(connection)
        bound = false
        server = null
        mutable.value = null
    }
}
