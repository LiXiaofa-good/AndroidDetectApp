package com.meaq.androiddetect.domain.export

import java.util.Locale

/** CSV（RFC 4180）与数值格式化工具 */
object Csv {

    /** 字段转义：含逗号/引号/换行时用双引号包裹并转义内部引号 */
    fun escape(field: String): String {
        if (field.contains(',') || field.contains('"') ||
            field.contains('\n') || field.contains('\r')
        ) {
            return "\"" + field.replace("\"", "\"\"") + "\""
        }
        return field
    }

    fun row(fields: List<String>): String =
        fields.joinToString(",") { escape(it) } + "\r\n"

    /** 毫秒值：保留 6 位小数（微秒级精度，视为未舍入原始值），避免科学计数法 */
    fun ms(v: Double): String = String.format(Locale.US, "%.6f", v)

    fun num(v: Double): String = String.format(Locale.US, "%.6f", v)

    fun numOrNull(v: Double?): String =
        if (v == null || v.isNaN() || v.isInfinite()) "N/A" else num(v)

    fun bool(b: Boolean): String = if (b) "1" else "0"
}