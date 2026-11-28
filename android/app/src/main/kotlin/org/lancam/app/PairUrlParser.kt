package org.lancam.app

/**
 * lancam://pair?h=<host>&p=<port>&c=<code> 解析（纯 Kotlin，可 JVM 单测）。
 *
 * 契约来源：docs/产品原型.md §7（观众页二维码内容）；Deep link 与扫码结果共用本解析。
 */
object PairUrlParser {

    /** 解析结果：host 不含端口；port 缺省 8080；code 为 6 位数字。 */
    data class PairInfo(val host: String, val port: Int, val code: String)

    /**
     * @param scheme Deeplink scheme（须为 "lancam"）
     * @param host    Deeplink host（须为 "pair"）
     * @param query   原始 query 串（如 "h=192.168.1.20&p=8080&c=123456"，可为 URL 编码）
     * @return 合法返回 PairInfo；scheme/host 不符或参数缺失/非法返回 null
     */
    fun parse(scheme: String?, host: String?, query: String?): PairInfo? {
        if (scheme != "lancam" || host != "pair" || query.isNullOrEmpty()) return null
        val params = query.split('&')
            .mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val k = urlDecode(kv.substring(0, idx))
                val v = urlDecode(kv.substring(idx + 1))
                k to v
            }
            .toMap()

        val h = params["h"]?.trim().orEmpty()
        val c = params["c"]?.trim().orEmpty()
        if (h.isEmpty()) return null
        if (!c.matches(Regex("^[0-9]{6}$"))) return null

        val p = params["p"]?.trim().orEmpty()
        val port = if (p.isEmpty()) 8080 else p.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return PairInfo(h, port, c)
    }

    /** application/x-www-form-urlencoded 解码（+ 为空格，%XX 十六进制）；非法序列原样保留。 */
    private fun urlDecode(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            when (val ch = s[i]) {
                '+' -> { append(' '); i++ }
                '%' -> {
                    if (i + 2 < s.length) {
                        val byte = s.substring(i + 1, i + 3).toIntOrNull(16)
                        if (byte != null) { append(byte.toChar()); i += 3 } else { append(ch); i++ }
                    } else {
                        append(ch); i++
                    }
                }
                else -> { append(ch); i++ }
            }
        }
    }
}
