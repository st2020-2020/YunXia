package app.yunxia.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yunxia.core.designsystem.R

/** Monospace style for paths, keys, ETags (13sp). */
val YunxiaMono = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 19.sp,
)

private val Inter = FontFamily(
    Font(R.font.inter_400, FontWeight.Normal),
    Font(R.font.inter_500, FontWeight.Medium),
    Font(R.font.inter_600, FontWeight.SemiBold),
    Font(R.font.inter_700, FontWeight.Bold),
)

private fun s(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Float = 0f) = TextStyle(
    fontFamily = Inter, fontWeight = weight, fontFeatureSettings = "tnum",
    fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp,
)

/** Title 21, body 16, secondary 14, caption 13, label 12. */
val YunxiaTypography = Typography(
    displayMedium = s(40, 50, FontWeight.Bold, -1.2f),
    displaySmall = s(32, 40),
    headlineLarge = s(34, 44, FontWeight.Bold, -1f),
    headlineMedium = s(26, 34, FontWeight.Bold, -0.6f),
    headlineSmall = s(19, 26, FontWeight.SemiBold, -0.4f),
    titleLarge = s(21, 28, FontWeight.SemiBold, -0.35f),
    titleMedium = s(16, 23, FontWeight.SemiBold, -0.1f),
    titleSmall = s(14, 20, FontWeight.Medium, 0.1f),
    bodyLarge = s(16, 24, spacing = 0f),
    bodyMedium = s(14, 20, spacing = 0f),
    bodySmall = s(13, 18, spacing = 0f),
    labelLarge = s(14, 20, FontWeight.Medium, 0.1f),
    labelMedium = s(12, 16, FontWeight.Medium, 0f),
    labelSmall = s(12, 16, FontWeight.Medium, 0f),
)

/** Chips 8, list thumbnails 10 (use explicitly), cards 12/16, large cards 20, sheets & dialogs 28. */
val YunxiaShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)
