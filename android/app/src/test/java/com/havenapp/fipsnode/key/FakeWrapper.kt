package com.havenapp.fipsnode.key

/** Stands in for Android Keystore: reversible, tamper-evident, and able to fail. */
class FakeWrapper : KeyWrapper {
    var broken = false
    private val tag = "wrapped:".toByteArray()

    override fun wrap(plain: ByteArray): ByteArray {
        check(!broken) { "keystore unavailable" }
        return tag + plain.map { (it.toInt() xor 0x5A).toByte() }
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        check(!broken) { "keystore unavailable" }
        require(wrapped.size > tag.size && wrapped.copyOf(tag.size).contentEquals(tag)) { "not wrapped by this key" }
        return wrapped.drop(tag.size).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }
}
