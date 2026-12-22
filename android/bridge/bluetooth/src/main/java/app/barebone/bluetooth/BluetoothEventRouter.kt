package app.barebone.bluetooth

/** Pure event routing for BLE isolation. No Android types. */
object BluetoothEventRouter {
    fun flagToDrop(event: String, scanError: Boolean, advertiseStarted: Boolean?): BluetoothRadioLock.Flag? {
        if (event == "ble.scanResult" && scanError) return BluetoothRadioLock.Flag.Scanning
        if (event == "ble.advertise" && advertiseStarted == false) {
            return BluetoothRadioLock.Flag.Advertising
        }
        return null
    }

    fun targets(
        event: String,
        deviceId: String?,
        radioOwnerId: String?,
        gattOwner: String?,
        interested: Set<String>,
    ): Set<String> {
        return when (event) {
            "ble.scanResult",
            "ble.advertise",
            "ble.serverConnection",
            "ble.serverService",
            "ble.serverReadRequest",
            "ble.serverWriteRequest",
            "ble.serverSubscription",
            "ble.serverExecuteWrite",
            "ble.serverMtu",
            -> radioOwnerId?.let { setOf(it) } ?: emptySet()
            "ble.connection",
            "ble.characteristic",
            "ble.mtu",
            "android.ble.phy",
            -> gattOwner?.let { setOf(it) } ?: emptySet()
            "android.ble.bond" -> setOfNotNull(radioOwnerId, gattOwner)
            "ble.adapter" -> interested
            else -> radioOwnerId?.let { setOf(it) } ?: emptySet()
        }
    }

    fun mayBondMac(
        requesterId: String,
        radioOwnerId: String?,
        gattOwner: String?,
    ): Boolean = radioOwnerId == requesterId || gattOwner == requesterId
}
