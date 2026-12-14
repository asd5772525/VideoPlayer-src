package com.vplayer.app.book.local

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * v1.6 TXT 编码识别（只看文件开头一段样本）：BOM → 严格 UTF-8 → UTF-16 无 BOM 启发式 → GB18030 / Big5 评分。
 */
object TextDecode {
    data class Detected(val charset: Charset, val bomBytes: Int)

    val GB18030: Charset = Charset.forName("GB18030")
    val BIG5: Charset = Charset.forName("Big5")

    fun detect(sample: ByteArray, len: Int = sample.size): Detected {
        val b = if (len < sample.size) sample.copyOf(len) else sample
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) return Detected(Charsets.UTF_8, 3)
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return Detected(Charsets.UTF_16LE, 2)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return Detected(Charsets.UTF_16BE, 2)
        utf16Guess(b)?.let { return Detected(it, 0) }
        if (validUtf8(b)) return Detected(Charsets.UTF_8, 0)
        // GB18030 与 Big5 都能解码时，按常用汉字命中率打分
        val gb = score(b, GB18030)
        val big5 = score(b, BIG5)
        return Detected(if (big5 > gb * 1.2 && big5 > 0) BIG5 else GB18030, 0)
    }

    /** 严格 UTF-8（样本末尾被截断的多字节字符不算错） */
    fun validUtf8(b: ByteArray): Boolean {
        var end = b.size
        // 去掉末尾不完整的多字节序列
        var k = end - 1
        var back = 0
        while (k >= 0 && back < 4 && (b[k].toInt() and 0xC0) == 0x80) { k--; back++ }
        if (k >= 0) {
            val lead = b[k].toInt() and 0xFF
            val need = when { lead >= 0xF0 -> 4; lead >= 0xE0 -> 3; lead >= 0xC0 -> 2; else -> 1 }
            if (need > back + 1) end = k
        }
        return runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b, 0, end))
        }.isSuccess
    }

    /** 无 BOM 的 UTF-16：偶数 / 奇数位置上的 0 字节明显偏多（ASCII 为主的文本），或者中文为主时按 GB / UTF-16 解码后的汉字比例比较 */
    private fun utf16Guess(b: ByteArray): Charset? {
        if (b.size < 64) return null
        var evenZero = 0; var oddZero = 0
        val n = b.size - b.size % 2
        for (i in 0 until n step 2) { if (b[i].toInt() == 0) evenZero++; if (b[i + 1].toInt() == 0) oddZero++ }
        val pairs = n / 2
        if (oddZero > pairs * 0.3 && evenZero < pairs * 0.05) return Charsets.UTF_16LE
        if (evenZero > pairs * 0.3 && oddZero < pairs * 0.05) return Charsets.UTF_16BE
        // 纯中文 UTF-16 没有 0 字节：看解码后 CJK 比例 + 换行位置
        if (!validUtf8(b)) {
            val le = cjkRatio(String(b, 0, n, Charsets.UTF_16LE))
            val gb = cjkRatio(String(b, GB18030))
            if (le > 0.6 && le > gb + 0.2 && hasNewline16(b, true)) return Charsets.UTF_16LE
            val be = cjkRatio(String(b, 0, n, Charsets.UTF_16BE))
            if (be > 0.6 && be > gb + 0.2 && hasNewline16(b, false)) return Charsets.UTF_16BE
        }
        return null
    }

    private fun hasNewline16(b: ByteArray, le: Boolean): Boolean {
        for (i in 0 until b.size - 1 step 2) {
            val (x, y) = if (le) b[i] to b[i + 1] else b[i + 1] to b[i]
            if (x.toInt() == 0x0A && y.toInt() == 0) return true
        }
        return b.size < 400
    }

    private fun cjkRatio(s: String): Double {
        if (s.isEmpty()) return 0.0
        var cjk = 0; var total = 0
        for (c in s) { if (c.isWhitespace()) continue; total++; if (c.code in 0x4E00..0x9FFF || c.code in 0x3000..0x303F || c.code in 0xFF00..0xFFEF) cjk++ }
        return if (total == 0) 0.0 else cjk.toDouble() / total
    }

    // 最常见的 200 个左右汉字（简繁都有），用来给 GB18030 / Big5 解码结果打分
    private const val COMMON = "的一是不了人我在有他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之过家学对可她里后小么心多天而能好都然没日于起还发成事只作当想看文无开手十用主行方又如前所本见经头面公同三已老从动两长知民样现分将外但身些与高意进把法此实回二理美点月明其种声全工己话儿者向情部正名定女问力机给等几很业最间新什打便位因重被走电四第门相次东政海口使教西再平真听世气信北少关并内加化由却代军产入先山五太水万市眼体别处总才场师书比住员九笑性通目华报立马命张活难神数件安表原车白应路期叫死常提感金何更反合放做系计或司利受光王果亲界及今京务制解各任至清物台象记边共风战干接它许八特觉望直服毛林题建南度统色字请交爱让认算论百吃义科怎元社术结六功指思非流每青管夫连远资队跟带花快条院变联言权往展该领传近留红治决周保达办运武半候七必城父强步完革深区即求品士转量空甚众技轻程告江语英基派满式李息写呢识极令黄德收脸钱党倒未持取设始版双历越史商千片容研像找友孩站广改议形委早房音火际则首单据导影失拿网香似斯专石若兵弟谁校读志飞观争究包组造落视济喜离虽坐集编宝谈府拉黑且随格尽剑讲布杀微怕母调局根曾准团段终乐切级克精哪官示冷域读風來說們個時會為麼這過後對開說發見長還進從現話國學問電點將與樣種幾經頭當無業"

    private fun score(b: ByteArray, cs: Charset): Int {
        val s = String(b, cs)
        var hit = 0
        for (c in s) { if (c == '\uFFFD') hit -= 5 else if (COMMON.indexOf(c) >= 0) hit++ }
        return hit
    }
}
