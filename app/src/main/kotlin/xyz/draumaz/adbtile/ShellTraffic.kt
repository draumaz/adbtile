package xyz.draumaz.adbtile

internal data class ShellTraffic(val bytes: Long, val packets: Long) {
    fun activeSince(previous: ShellTraffic?): Boolean {
        if (previous == null || bytes < previous.bytes || packets <= previous.packets) return false
        // Exclude header-only ACKs and TCP keepalives, including IPv6 with timestamps.
        // ADB commands and stream flow control carry TLS payload in addition to headers.
        return bytes - previous.bytes > (packets - previous.packets) * 72
    }
}
