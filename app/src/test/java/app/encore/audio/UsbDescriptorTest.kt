package app.encore.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parses descriptor sets laid out like real UAC2 dongles and UAC1 DACs. */
class UsbDescriptorTest {
    private fun b(vararg v: Int) = v.map { it.toByte() }

    private fun uac2(): ByteArray {
        val d = ArrayList<Byte>()
        d += b(18, 1, 0x00, 0x02, 0xEF, 2, 1, 64, 0x34, 0x12, 0x78, 0x56, 0, 1, 1, 2, 3, 1) // device
        d += b(9, 2, 0, 0, 3, 1, 0, 0x80, 50) // config
        d += b(8, 0x0B, 0, 3, 1, 0, 0x20, 0) // IAD
        d += b(9, 4, 0, 0, 0, 1, 1, 0x20, 0) // AC interface, UAC2
        d += b(9, 0x24, 1, 0, 2, 8, 0, 0, 0) // AC header
        d += b(8, 0x24, 0x0A, 0x29, 3, 7, 0, 0) // clock source 0x29
        d += b(17, 0x24, 2, 1, 1, 1, 0, 0x29, 2, 3, 0, 0, 0, 0, 0, 0, 0) // input terminal 1 (USB streaming), clock 0x29
        d += b(18, 0x24, 6, 2, 1, 0x0F, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0) // feature unit 2: master mute+volume
        d += b(12, 0x24, 3, 3, 2, 3, 0, 2, 0x29, 0, 0, 0) // output terminal 3 (headphones) from FU 2
        // AS interface 1: alt 0 (no endpoints), alt 1 = 16-bit, alt 2 = 24-bit in 32
        d += b(9, 4, 1, 0, 0, 1, 2, 0x20, 0)
        for ((alt, slot, bits) in listOf(Triple(1, 2, 16), Triple(2, 4, 24))) {
            d += b(9, 4, 1, alt, 2, 1, 2, 0x20, 0)
            d += b(16, 0x24, 1, 1, 0, 1, 1, 0, 0, 0, 2, 3, 0, 0, 0, 0) // AS_GENERAL: terminal 1, PCM, 2 ch
            d += b(6, 0x24, 2, 1, slot, bits) // format type I
            d += b(7, 5, 0x01, 0x05, 0x10, 0x02, 1) // ISO OUT async, 528 bytes, interval 1
            d += b(8, 0x25, 1, 0, 0, 0, 0, 0)
            d += b(7, 5, 0x81, 0x11, 4, 0, 4) // ISO IN feedback
        }
        d += b(9, 4, 2, 0, 1, 3, 0, 0, 0) // a HID interface after, ignored
        return d.toByteArray()
    }

    private fun uac1(): ByteArray {
        val d = ArrayList<Byte>()
        d += b(9, 2, 0, 0, 2, 1, 0, 0x80, 50)
        d += b(9, 4, 0, 0, 0, 1, 1, 0, 0) // AC, UAC1
        d += b(9, 0x24, 1, 0, 1, 30, 0, 1, 1)
        d += b(12, 0x24, 2, 1, 1, 1, 0, 2, 3, 0, 0, 0) // IT 1
        d += b(10, 0x24, 6, 2, 1, 1, 0x03, 0, 0, 0) // FU 2, bControlSize 1, master mute+volume
        d += b(9, 0x24, 3, 3, 2, 3, 0, 2, 0) // OT 3 from FU 2
        d += b(9, 4, 1, 0, 0, 1, 2, 0, 0)
        d += b(9, 4, 1, 1, 2, 1, 2, 0, 0)
        d += b(7, 0x24, 1, 1, 1, 1, 0) // AS_GENERAL, PCM
        d += b(14, 0x24, 2, 1, 2, 2, 16, 2, 0x44, 0xAC, 0x00, 0x80, 0xBB, 0x00) // 2ch 16-bit, 44.1 + 48 kHz
        d += b(9, 5, 0x02, 0x05, 200, 0, 1, 0, 0x82) // ISO OUT async, sync ep 0x82
        d += b(7, 0x25, 1, 1, 0, 0, 0)
        d += b(9, 5, 0x82, 0x01, 3, 0, 1, 3, 0) // sync endpoint (UAC1: no usage bits)
        return d.toByteArray()
    }

    @Test fun parsesUac2Dongle() {
        val d = UacDescriptor.parse(uac2())!!
        assertTrue(d.uac2)
        assertEquals(0, d.acIface)
        assertEquals(listOf(0, 1), d.audioIfaces)
        assertEquals(2, d.alts.size)
        val a24 = d.alts.first { it.alt == 2 }
        assertEquals(4, a24.subslot); assertEquals(24, a24.bits); assertEquals(2, a24.channels)
        assertEquals(0x01, a24.ep); assertEquals(528, a24.maxPacket); assertEquals(1, a24.sync)
        assertEquals(0x81, a24.fbEp); assertEquals(4, a24.fbMaxPacket)
        assertEquals(1, a24.terminal)
        assertEquals(0x0A, d.subtype(0x29))
        assertEquals(0x06, d.subtype(2))
    }

    @Test fun parsesUac1Dac() {
        val d = UacDescriptor.parse(uac1())!!
        assertTrue(!d.uac2)
        val a = d.alts.single()
        assertEquals(listOf(44100, 48000), a.rates)
        assertEquals(2, a.subslot); assertEquals(16, a.bits); assertEquals(2, a.channels)
        assertEquals(0x02, a.ep); assertEquals(0x82, a.fbEp); assertEquals(3, a.fbMaxPacket); assertEquals(1, a.sync)
    }

    @Test fun rejectsNonAudio() {
        assertEquals(null, UacDescriptor.parse(byteArrayOf(9, 2, 0, 0, 1, 1, 0, 0x80.toByte(), 50, 9, 4, 0, 0, 1, 3, 1, 1, 0)))
    }
}
