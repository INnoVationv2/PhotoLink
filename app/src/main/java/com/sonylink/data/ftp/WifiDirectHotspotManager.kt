package com.sonylink.data.ftp

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

data class HotspotStatus(
    val isGroupActive: Boolean = false,
    val ssid: String = WifiDirectHotspotManager.DEFAULT_DIRECT_SSID,
    val passphrase: String = WifiDirectHotspotManager.DEFAULT_DIRECT_PASSPHRASE,
    val fixedIp: String = EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP,
    val lanIp: String? = null,
    val connectedClientCount: Int = 0,
    val connectedClientName: String? = null,
    val permissionMissing: Boolean = false
)

/**
 * Creates a fixed-IP (192.168.49.1) local Wi-Fi Direct Autonomous Group Owner hotspot
 * (`DIRECT-SL-SonyLink`) so the Sony A7C II only needs to be configured ONCE forever,
 * avoiding Android 11+ Personal Hotspot IP randomization.
 */
class WifiDirectHotspotManager(private val context: Context) {

    private val p2pManager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _status = MutableStateFlow(HotspotStatus(lanIp = detectLanIpv4()))
    val status: StateFlow<HotspotStatus> = _status.asStateFlow()

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION,
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION,
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> refreshGroupInfo()
            }
        }
    }

    fun hasRequiredPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.NEARBY_WIFI_DEVICES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun startHotspot() {
        val currentLan = detectLanIpv4()
        if (!hasRequiredPermission()) {
            _status.value = _status.value.copy(
                permissionMissing = true,
                lanIp = currentLan
            )
            return
        }

        val mgr = p2pManager ?: return
        if (channel == null) {
            channel = mgr.initialize(context.applicationContext, Looper.getMainLooper(), null)
        }
        registerReceiverIfNeeded()

        val ch = channel ?: return
        mgr.requestGroupInfo(ch) { existingGroup ->
            if (existingGroup != null && existingGroup.isGroupOwner) {
                updateFromGroup(
                    ssid = existingGroup.networkName ?: DEFAULT_DIRECT_SSID,
                    passphrase = existingGroup.passphrase ?: DEFAULT_DIRECT_PASSPHRASE,
                    clientCount = existingGroup.clientList?.size ?: 0,
                    clientName = existingGroup.clientList?.firstOrNull()?.deviceName
                )
            } else {
                val config = WifiP2pConfig.Builder()
                    .setNetworkName(DEFAULT_DIRECT_SSID)
                    .setPassphrase(DEFAULT_DIRECT_PASSPHRASE)
                    .enablePersistentMode(true)
                    .build()

                mgr.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        refreshGroupInfo()
                    }

                    override fun onFailure(reason: Int) {
                        // Fallback: ask system to create default autonomous group if custom SSID busy
                        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                            override fun onSuccess() = refreshGroupInfo()
                            override fun onFailure(r: Int) {
                                _status.value = _status.value.copy(lanIp = detectLanIpv4())
                            }
                        })
                    }
                })
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopHotspot() {
        unregisterReceiverIfNeeded()
        val mgr = p2pManager
        val ch = channel
        if (mgr != null && ch != null) {
            runCatching {
                mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {}
                    override fun onFailure(reason: Int) {}
                })
            }
        }
        _status.value = HotspotStatus(
            isGroupActive = false,
            lanIp = detectLanIpv4(),
            permissionMissing = !hasRequiredPermission()
        )
    }

    @SuppressLint("MissingPermission")
    fun refreshGroupInfo() {
        val currentLan = detectLanIpv4()
        if (!hasRequiredPermission()) {
            _status.value = _status.value.copy(permissionMissing = true, lanIp = currentLan)
            return
        }
        val mgr = p2pManager ?: return
        val ch = channel ?: return
        mgr.requestGroupInfo(ch) { group ->
            if (group != null && group.isGroupOwner) {
                updateFromGroup(
                    ssid = group.networkName ?: DEFAULT_DIRECT_SSID,
                    passphrase = group.passphrase ?: DEFAULT_DIRECT_PASSPHRASE,
                    clientCount = group.clientList?.size ?: 0,
                    clientName = group.clientList?.firstOrNull()?.deviceName
                )
            } else {
                _status.value = _status.value.copy(
                    isGroupActive = false,
                    connectedClientCount = 0,
                    connectedClientName = null,
                    lanIp = currentLan,
                    permissionMissing = false
                )
            }
        }
    }

    private fun updateFromGroup(
        ssid: String,
        passphrase: String,
        clientCount: Int,
        clientName: String?
    ) {
        _status.value = HotspotStatus(
            isGroupActive = true,
            ssid = ssid,
            passphrase = passphrase,
            fixedIp = EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP,
            lanIp = detectLanIpv4(),
            connectedClientCount = clientCount,
            connectedClientName = clientName,
            permissionMissing = false
        )
    }

    private fun registerReceiverIfNeeded() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(
            context,
            p2pReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    private fun unregisterReceiverIfNeeded() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(p2pReceiver) }
        receiverRegistered = false
    }

    fun detectLanIpv4(): String? {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val props = active?.let { cm.getLinkProperties(it) }
            val linkIpv4 = props?.linkAddresses
                ?.map { it.address }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull { !it.isLoopbackAddress && it.hostAddress != EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP }
            if (linkIpv4 != null) return linkIpv4.hostAddress

            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                if (!nif.name.startsWith("wlan") && !nif.name.startsWith("ap")) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (ip != null && ip != EmbeddedFtpServer.WIFI_DIRECT_FIXED_IP) return ip
                    }
                }
            }
        }
        return null
    }

    companion object {
        // Android Wi-Fi Direct SSIDs must match DIRECT-xy-... format
        const val DEFAULT_DIRECT_SSID = "DIRECT-SL-SonyLink"
        const val DEFAULT_DIRECT_PASSPHRASE = "sonylink88"
    }
}
