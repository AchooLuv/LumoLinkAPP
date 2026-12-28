package io.github.achooluv.lumolinkapp

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import io.github.achooluv.lumolinkapp.data.ServerStore

class TransferService : Service() {
    private val transfers by lazy { TransferController.get(this) }
    private var profile: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            (profile ?: ServerStore(this).lastUsedId())?.let { transfers.setBackground(it, false) }
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(PROFILE) ?: ServerStore(this).lastUsedId()
        if (id == null || !transfers.wantsBackground(id)) {
            stopSelf()
            return START_NOT_STICKY
        }
        profile = id
        ServiceCompat.startForeground(this, TransferNotifications.SERVICE_ID, TransferNotifications.service(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        transfers.service(true, id)
        return START_STICKY
    }

    override fun onDestroy() {
        transfers.service(false)
        super.onDestroy()
    }

    companion object {
        const val STOP = "io.github.achooluv.lumolinkapp.STOP_TRANSFER"
        const val PROFILE = "transfer_profile"
    }
}
