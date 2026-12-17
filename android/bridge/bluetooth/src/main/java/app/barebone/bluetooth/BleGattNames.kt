package app.barebone.bluetooth

import android.bluetooth.BluetoothGattCharacteristic

/**
 * Characteristic property and permission names a web app passes to bleServerAddService. An unknown name used to be
 * dropped without a word, so `writeWithoutResponse` (the iOS and Web Bluetooth spelling) silently left a
 * characteristic without that property; now it is accepted, and anything else unknown is an error.
 */
object BleGattNames {
    private val PROPERTIES = mapOf(
        "broadcast" to BluetoothGattCharacteristic.PROPERTY_BROADCAST,
        "read" to BluetoothGattCharacteristic.PROPERTY_READ,
        "write" to BluetoothGattCharacteristic.PROPERTY_WRITE,
        "writeNoResponse" to BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        "writeWithoutResponse" to BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        "notify" to BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        "indicate" to BluetoothGattCharacteristic.PROPERTY_INDICATE,
        "signed" to BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE,
        "extended" to BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS,
    )
    private val PERMISSIONS = mapOf(
        "read" to BluetoothGattCharacteristic.PERMISSION_READ,
        "write" to BluetoothGattCharacteristic.PERMISSION_WRITE,
        "readEncrypted" to BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
        "writeEncrypted" to BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED,
    )

    /** Property bits; none given means read, write and notify. */
    fun properties(names: List<String>): Int {
        val p = names.fold(0) { acc, n -> acc or (PROPERTIES[n] ?: 0) }
        return if (p != 0) p else
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY
    }

    /** Permission bits; none given means read and write. */
    fun permissions(names: List<String>): Int {
        val p = names.fold(0) { acc, n -> acc or (PERMISSIONS[n] ?: 0) }
        return if (p != 0) p else BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
    }

    /** The error for the first name that is not a known property or permission, or null when all are known. */
    fun unknown(properties: List<String>, permissions: List<String>): String? {
        properties.firstOrNull { it !in PROPERTIES }?.let {
            return "unknown characteristic property \"$it\" (use ${PROPERTIES.keys.joinToString(", ")})"
        }
        permissions.firstOrNull { it !in PERMISSIONS }?.let {
            return "unknown characteristic permission \"$it\" (use ${PERMISSIONS.keys.joinToString(", ")})"
        }
        return null
    }
}
