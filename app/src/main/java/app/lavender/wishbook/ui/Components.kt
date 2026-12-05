package app.lavender.wishbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lavender.wishbook.data.AppData
import app.lavender.wishbook.data.Category
import app.lavender.wishbook.data.Currency
import app.lavender.wishbook.data.Settings
import app.lavender.wishbook.data.Item
import app.lavender.wishbook.data.YM
import app.lavender.wishbook.data.allocsOf
import java.util.Locale
import kotlin.math.abs

/** 当前记账设置，供各处格式化金额 */
val LocalSettings = staticCompositionLocalOf { Settings() }

private fun symbol(cur: Currency, base: Currency): String =
    if (cur == base) when (cur) { Currency.JPY, Currency.CNY -> "¥"; Currency.USD -> "$" }
    else when (cur) { Currency.JPY -> "JP¥"; Currency.CNY -> "CN¥"; Currency.USD -> "US$" }

/** 金额格式化；整数时不显示小数点后的 00 */
fun formatMoney(minor: Long, cur: Currency, base: Currency): String {
    val sign = if (minor < 0) "-" else ""
    val a = abs(minor)
    val whole = String.format(Locale.US, "%,d", a / cur.scale)
    val frac = a % cur.scale
    val tail = if (cur.decimals > 0 && frac != 0L) "." + frac.toString().padStart(cur.decimals, '0') else ""
    return sign + symbol(cur, base) + whole + tail
}

@Composable
fun money(minor: Long, cur: Currency? = null): String {
    val base = LocalSettings.current.currency
    return formatMoney(minor, cur ?: base, base)
}

@Composable
fun signedMoney(v: Long): String = (if (v > 0) "+" else "") + money(v)

/** 输入框文本 → 最小单位整数 */
fun parseMoney(text: String, cur: Currency): Long? {
    if (text.isBlank()) return null
    return text.toBigDecimalOrNull()?.let {
        runCatching { it.movePointRight(cur.decimals).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact() }.getOrNull()
    }
}

/** 最小单位整数 → 输入框文本 */
fun moneyInput(minor: Long, cur: Currency): String =
    if (cur.decimals == 0) minor.toString()
    else java.math.BigDecimal.valueOf(minor, cur.decimals).stripTrailingZeros().toPlainString()

val PriorityLabels = listOf("特别想要", "普通", "随缘")

@Composable
fun priorityColor(p: Int): Color = when (p) {
    0 -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outlineVariant
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    color: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = shape, color = color) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
        }
    } else {
        Surface(modifier = modifier.fillMaxWidth(), shape = shape, color = color) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
        }
    }
}

@Composable
fun PriorityDot(p: Int) {
    Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
        when (p) {
            0 -> Icon(Icons.Rounded.Star, contentDescription = "特别想要", tint = priorityColor(p), modifier = Modifier.size(16.dp))
            2 -> Box(Modifier.size(9.dp).border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape))
            else -> Box(Modifier.size(8.dp).clip(CircleShape).background(priorityColor(p)))
        }
    }
}

@Composable
fun CatTag(cat: Category?) {
    if (cat == null) return
    val c = CategoryColors[cat.color.mod(CategoryColors.size)]
    Text(
        cat.name,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(c.copy(alpha = 0.32f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
fun SectionHeader(
    title: String,
    trailing: String? = null,
    trailingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clip(MaterialTheme.shapes.small).clickable(onClick = onClick) else Modifier)
            .padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = MaterialTheme.typography.labelLarge, color = trailingColor)
    }
}

@Composable
fun EmptyHint(title: String, sub: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("( ˘ᵕ˘ )", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true, plusEnabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = onMinus, enabled = minusEnabled) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "减少")
        }
        Text(value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 104.dp))
        FilledTonalIconButton(onClick = onPlus, enabled = plusEnabled) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "增加")
        }
    }
}

@Composable
fun MoneyField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    cur: Currency,
    modifier: Modifier = Modifier,
    hint: String? = null,
) {
    val base = LocalSettings.current.currency
    OutlinedTextField(
        value = value,
        onValueChange = { t ->
            // 只允许数字和（有小数的货币）一个小数点，最多两位小数
            var dot = false
            val f = t.filter { c -> c.isDigit() || (c == '.' && cur.decimals > 0 && !dot).also { if (c == '.') dot = true } }
            val parts = f.split('.')
            onChange((if (parts.size > 1) parts[0].take(10) + "." + parts[1].take(cur.decimals) else f.take(10)))
        },
        label = { Text(label) },
        prefix = { Text(formatMoney(0, cur, base).dropLast(1) + " ") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (cur.decimals > 0) KeyboardType.Decimal else KeyboardType.Number),
        supportingText = parseMoney(value, cur)?.let { v -> { Text(formatMoney(v, cur, base) + (hint?.let { "  $it" } ?: "")) } },
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
fun ActionRow(icon: ImageVector, text: String, color: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (color == MaterialTheme.colorScheme.onSurface) MaterialTheme.colorScheme.primary else color)
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

@Composable
fun ItemTitle(item: Item, modifier: Modifier = Modifier) {
    Text(
        item.name,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** 清单里显示的计划状态 */
fun planText(d: AppData, item: Item): String {
    val a = d.allocsOf(item.id)
    if (a.isEmpty()) return if (item.priority == 2) "随缘" else "未安排"
    if (a.size == 1) return if (a[0].done) "${YM.short(a[0].month)} 已存" else "${YM.short(a[0].month)} 计划"
    return "分${a.size}期 · ${YM.short(a.first().month)}起 · 已存${a.count { it.done }}期"
}

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    numeric: Boolean,
    onDismiss: () -> Unit,
    cur: Currency = Currency.JPY,
    extra: (@Composable () -> Unit)? = null,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val ok = if (numeric) parseMoney(text, cur) != null else text.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (numeric) MoneyField(text, { text = it }, "金额", cur)
                else OutlinedTextField(text, { text = it.take(20) }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
                extra?.invoke()
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text.trim()) }, enabled = ok) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
