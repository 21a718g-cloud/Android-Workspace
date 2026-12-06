package com.androidworkspace.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.unit.ColorProvider
import com.androidworkspace.R

class GeminiQuotaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = GeminiQuotaWidget()
}

class ClaudeQuotaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ClaudeQuotaWidget()
}

class GeminiQuotaWidget : BaseFamilyQuotaWidget(WidgetModelFamily.GEMINI)

class ClaudeQuotaWidget : BaseFamilyQuotaWidget(WidgetModelFamily.CLAUDE_GPT)

abstract class BaseFamilyQuotaWidget(
    private val family: WidgetModelFamily
) : GlanceAppWidget() {

    companion object {
        private val SIZE_2X2 = DpSize(110.dp, 110.dp)
        private val SIZE_4X2 = DpSize(215.dp, 110.dp)
    }

    override val sizeMode = SizeMode.Responsive(setOf(SIZE_2X2, SIZE_4X2))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initialSnapshot = WidgetStateStore.readSnapshot(context)
        provideContent {
            val liveSnapshot by WidgetStateStore.snapshotFlow.collectAsState()
            val snapshot = liveSnapshot ?: initialSnapshot
            AgyaWidgetTheme {
                FamilyQuotaWidgetContent(
                    context = context,
                    snapshot = snapshot,
                    family = family
                )
            }
        }
    }
}

private data class RefreshPillSpec(
    val label: String,
    val iconRes: Int,
    val colors: WidgetStatusColors,
    val semanticDesc: String,
    val action: Action?
)

@Composable
private fun FamilyQuotaWidgetContent(
    context: Context,
    snapshot: WidgetStateSnapshot,
    family: WidgetModelFamily
) {
    val size = LocalSize.current
    val glanceContext = LocalContext.current
    val isWide4x2 = size.width >= 215.dp
    val isAuthenticated = snapshot.setupCompleted && snapshot.hasCredentials

    val selectedGroup = WidgetStateStore.selectQuotaGroupForFamily(
        groups = snapshot.quotaGroups,
        family = family
    )
    val dailyCounters = snapshot.dailyCountersFor(family)

    val defaultTitle = when (family) {
        WidgetModelFamily.GEMINI -> "Gemini"
        WidgetModelFamily.CLAUDE_GPT -> "Claude / GPT"
    }
    val groupLabel = selectedGroup?.groupName
        ?.replace(" Models", "", ignoreCase = true)
        ?.replace(" models", "", ignoreCase = true)
        ?.ifBlank { defaultTitle }
        ?: defaultTitle

    val primaryAction = if (isAuthenticated) {
        WidgetDeepLinkRouter.activityAction(context, "/usage")
    } else {
        WidgetDeepLinkRouter.activityAction(context, "/setup")
    }

    val refreshPill = buildRefreshPillSpec(
        context = context,
        snapshot = snapshot,
        isAuthenticated = isAuthenticated
    )

    val fiveHourWindow = if (isAuthenticated) selectedGroup?.fiveHour else null
    val weeklyWindow = if (isAuthenticated) selectedGroup?.weekly else null

    val trackArgb = GlanceTheme.colors.outline.getColor(glanceContext).toArgb()
    val primaryArgb = GlanceTheme.colors.primary.getColor(glanceContext).toArgb()
    val tertiaryArgb = GlanceTheme.colors.tertiary.getColor(glanceContext).toArgb()
    val warningArgb = AgyaWidgetColors.warning.accent.getColor(glanceContext).toArgb()
    val errorArgb = GlanceTheme.colors.error.getColor(glanceContext).toArgb()

    if (isWide4x2) {
        WideM3QuotaWidget(
            snapshot = snapshot,
            dailyCounters = dailyCounters,
            groupLabel = groupLabel,
            isAuthenticated = isAuthenticated,
            fiveHour = fiveHourWindow,
            weekly = weeklyWindow,
            refreshPill = refreshPill,
            primaryAction = primaryAction,
            trackArgb = trackArgb,
            fiveHourArgb = primaryArgb,
            weeklyArgb = tertiaryArgb,
            warningArgb = warningArgb,
            errorArgb = errorArgb
        )
    } else {
        CompactM3QuotaWidget(
            snapshot = snapshot,
            dailyCounters = dailyCounters,
            groupLabel = groupLabel,
            isAuthenticated = isAuthenticated,
            fiveHour = fiveHourWindow,
            weekly = weeklyWindow,
            refreshPill = refreshPill,
            primaryAction = primaryAction,
            trackArgb = trackArgb,
            fiveHourArgb = primaryArgb,
            weeklyArgb = tertiaryArgb,
            warningArgb = warningArgb,
            errorArgb = errorArgb
        )
    }
}

@Composable
private fun buildRefreshPillSpec(
    context: Context,
    snapshot: WidgetStateSnapshot,
    isAuthenticated: Boolean
): RefreshPillSpec {
    val lastStamp = if (snapshot.quotaRefreshedMs > 0L) {
        ". Last updated ${formatLastRefreshedStamp(snapshot.quotaRefreshedMs)}"
    } else {
        ". Tap to load"
    }
    return when {
        !snapshot.setupCompleted -> RefreshPillSpec(
            label = "Setup",
            iconRes = R.drawable.ic_widget_error,
            colors = AgyaWidgetColors.warning,
            semanticDesc = "Setup incomplete. Tap to finish setup",
            action = WidgetDeepLinkRouter.activityAction(context, "/setup")
        )
        !isAuthenticated -> RefreshPillSpec(
            label = "Offline",
            iconRes = R.drawable.ic_widget_error,
            colors = AgyaWidgetColors.neutral(),
            semanticDesc = "Offline. Tap to sign in",
            action = WidgetDeepLinkRouter.activityAction(context, "/setup")
        )
        snapshot.refreshState == WidgetRefreshState.SYNCING -> RefreshPillSpec(
            label = "Syncing...",
            iconRes = R.drawable.ic_widget_sync,
            colors = AgyaWidgetColors.primary(),
            semanticDesc = "Syncing quota",
            action = null
        )
        snapshot.refreshState == WidgetRefreshState.SYNCED -> RefreshPillSpec(
            label = "Synced",
            iconRes = R.drawable.ic_widget_check,
            colors = AgyaWidgetColors.success,
            semanticDesc = "Quota synced",
            action = refreshQuotaAction()
        )
        snapshot.refreshState == WidgetRefreshState.ERROR -> RefreshPillSpec(
            label = "Retry",
            iconRes = R.drawable.ic_widget_error,
            colors = AgyaWidgetColors.error(),
            semanticDesc = "Quota refresh failed. Tap to retry",
            action = refreshQuotaAction()
        )
        snapshot.quotaRefreshedMs <= 0L -> RefreshPillSpec(
            label = "Refresh",
            iconRes = R.drawable.ic_widget_refresh,
            colors = AgyaWidgetColors.primary(),
            semanticDesc = "Refresh quota. Tap to load",
            action = refreshQuotaAction()
        )
        else -> RefreshPillSpec(
            label = "Refresh",
            iconRes = R.drawable.ic_widget_refresh,
            colors = AgyaWidgetColors.neutral(),
            semanticDesc = "Refresh quota$lastStamp",
            action = refreshQuotaAction()
        )
    }
}

@Composable
private fun CompactM3QuotaWidget(
    snapshot: WidgetStateSnapshot,
    dailyCounters: DailyTokenCounters,
    groupLabel: String,
    isAuthenticated: Boolean,
    fiveHour: WidgetQuotaWindow?,
    weekly: WidgetQuotaWindow?,
    refreshPill: RefreshPillSpec,
    primaryAction: Action,
    trackArgb: Int,
    fiveHourArgb: Int,
    weeklyArgb: Int,
    warningArgb: Int,
    errorArgb: Int
) {
    Column(
        modifier = GlanceModifier
            .agyaWidgetRoot(padding = 10.dp)
            .clickable(primaryAction)
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WorkSpaceSquircleLogo(size = 24.dp, contentDescription = "Android WorkSpace")
            Spacer(GlanceModifier.width(5.dp))
            Box(
                modifier = GlanceModifier.defaultWeight(),
                contentAlignment = Alignment.CenterStart
            ) {
                WidgetTitleShadowBadge(
                    title = groupLabel,
                    fontSizeSp = 12f,
                    horizontalPadding = 6.dp,
                    verticalPadding = 3.dp
                )
            }
            Spacer(GlanceModifier.width(4.dp))
            Box(
                modifier = GlanceModifier
                    .background(refreshPill.colors.container)
                    .cornerRadius(AgyaWidgetShapes.pillRadius)
                    .let { base -> if (refreshPill.action != null) base.clickable(refreshPill.action) else base }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .semantics { contentDescription = refreshPill.semanticDesc },
                contentAlignment = Alignment.Center
            ) {
                Image(
                    provider = ImageProvider(refreshPill.iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(refreshPill.colors.onContainer),
                    modifier = GlanceModifier.size(14.dp)
                )
            }
        }

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            M3QuotaWindowRow(
                shortLabel = "5h",
                spokenLabel = "5 hour quota",
                window = fiveHour,
                isAuthenticated = isAuthenticated,
                isWide4x2 = false,
                trackArgb = trackArgb,
                nominalActiveArgb = fiveHourArgb,
                warningArgb = warningArgb,
                errorArgb = errorArgb
            )
            Spacer(GlanceModifier.height(5.dp))
            M3QuotaWindowRow(
                shortLabel = "Wk",
                spokenLabel = "Weekly quota",
                window = weekly,
                isAuthenticated = isAuthenticated,
                isWide4x2 = false,
                trackArgb = trackArgb,
                nominalActiveArgb = weeklyArgb,
                warningArgb = warningArgb,
                errorArgb = errorArgb
            )
        }

        val hasDailyUsage = dailyCounters.totalTokens > 0L
        val showSetupPill = !snapshot.setupCompleted && !hasDailyUsage
        val showOfflinePill = !isAuthenticated && !hasDailyUsage
        val isRecovery = showSetupPill || showOfflinePill
        val pillBg = if (isRecovery) {
            GlanceTheme.colors.errorContainer
        } else {
            GlanceTheme.colors.secondaryContainer
        }
        val pillFg = if (isRecovery) {
            GlanceTheme.colors.onErrorContainer
        } else {
            GlanceTheme.colors.onSecondaryContainer
        }
        val iconTint = if (isRecovery) pillFg else GlanceTheme.colors.primary
        val pillLabel = when {
            showSetupPill -> "Finish setup"
            showOfflinePill -> "Offline · Sign in"
            !isAuthenticated && hasDailyUsage -> "Offline · ${formatCompactCount(dailyCounters.totalTokens)}"
            else -> "Today: ${formatCompactCount(dailyCounters.totalTokens)}"
        }
        val pillSemanticDesc = when {
            showSetupPill -> "Setup incomplete. Tap to finish setup"
            showOfflinePill -> "Offline. Tap to sign in"
            !isAuthenticated && hasDailyUsage -> "Offline. Used today for $groupLabel: ${dailyCounters.totalTokens} tokens"
            else -> "Used today for $groupLabel: ${dailyCounters.totalTokens} tokens"
        }

        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(pillBg)
                .cornerRadius(AgyaWidgetShapes.pillRadius)
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .semantics { contentDescription = pillSemanticDesc },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                provider = ImageProvider(
                    if (isRecovery) R.drawable.ic_widget_error else R.drawable.ic_widget_token
                ),
                contentDescription = null,
                colorFilter = ColorFilter.tint(iconTint),
                modifier = GlanceModifier.size(12.dp)
            )
            Spacer(GlanceModifier.width(5.dp))
            Text(
                text = pillLabel,
                style = AgyaWidgetTypography.labelSmall.copy(
                    color = pillFg,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WideM3QuotaWidget(
    snapshot: WidgetStateSnapshot,
    dailyCounters: DailyTokenCounters,
    groupLabel: String,
    isAuthenticated: Boolean,
    fiveHour: WidgetQuotaWindow?,
    weekly: WidgetQuotaWindow?,
    refreshPill: RefreshPillSpec,
    primaryAction: Action,
    trackArgb: Int,
    fiveHourArgb: Int,
    weeklyArgb: Int,
    warningArgb: Int,
    errorArgb: Int
) {
    val hasUsage = dailyCounters.totalTokens > 0L || dailyCounters.turnCount > 0

    Column(
        modifier = GlanceModifier
            .agyaWidgetRoot(padding = 12.dp)
            .clickable(primaryAction)
    ) {
        // Header: Brand squircle + shadowed custom-font title badge + Tonal status/refresh pill
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WorkSpaceSquircleLogo(size = 28.dp, contentDescription = "Android WorkSpace")
            Spacer(GlanceModifier.width(8.dp))
            Box(
                modifier = GlanceModifier.defaultWeight(),
                contentAlignment = Alignment.CenterStart
            ) {
                WidgetTitleShadowBadge(
                    title = groupLabel,
                    fontSizeSp = 14f,
                    horizontalPadding = 9.dp,
                    verticalPadding = 4.dp
                )
            }
            Spacer(GlanceModifier.width(8.dp))
            Row(
                modifier = GlanceModifier
                    .background(refreshPill.colors.container)
                    .cornerRadius(AgyaWidgetShapes.pillRadius)
                    .let { base -> if (refreshPill.action != null) base.clickable(refreshPill.action) else base }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .semantics { contentDescription = refreshPill.semanticDesc },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    provider = ImageProvider(refreshPill.iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(refreshPill.colors.onContainer),
                    modifier = GlanceModifier.size(13.dp)
                )
                Spacer(GlanceModifier.width(5.dp))
                Text(
                    text = refreshPill.label,
                    style = AgyaWidgetTypography.labelSmall.copy(
                        color = refreshPill.colors.onContainer,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }
        }

        Spacer(GlanceModifier.height(8.dp))

        // Two-pane M3 body: Quota progress card + Daily usage tonal card
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Pane: 5h & Weekly M3 linear progress indicators
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .background(GlanceTheme.colors.surfaceVariant)
                    .cornerRadius(R.dimen.widget_inner_radius)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                M3QuotaWindowRow(
                    shortLabel = "5h",
                    spokenLabel = "5 hour quota",
                    window = fiveHour,
                    isAuthenticated = isAuthenticated,
                    isWide4x2 = true,
                    trackArgb = trackArgb,
                    nominalActiveArgb = fiveHourArgb,
                    warningArgb = warningArgb,
                    errorArgb = errorArgb
                )
                Spacer(GlanceModifier.height(7.dp))
                M3QuotaWindowRow(
                    shortLabel = "Wk",
                    spokenLabel = "Weekly quota",
                    window = weekly,
                    isAuthenticated = isAuthenticated,
                    isWide4x2 = true,
                    trackArgb = trackArgb,
                    nominalActiveArgb = weeklyArgb,
                    warningArgb = warningArgb,
                    errorArgb = errorArgb
                )
                if (isAuthenticated && snapshot.quotaRefreshedMs > 0L) {
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        text = formatLastRefreshedStamp(snapshot.quotaRefreshedMs),
                        style = AgyaWidgetTypography.labelSmall.copy(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        maxLines = 1
                    )
                }
            }

            Spacer(GlanceModifier.width(8.dp))

            // Right Pane: Daily Token Usage M3 Tonal Card
            Column(
                modifier = GlanceModifier
                    .defaultWeight()
                    .fillMaxHeight()
                    .background(GlanceTheme.colors.secondaryContainer)
                    .cornerRadius(R.dimen.widget_inner_radius)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        provider = ImageProvider(R.drawable.ic_widget_token),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                        modifier = GlanceModifier.size(13.dp)
                    )
                    Spacer(GlanceModifier.width(4.dp))
                    Text(
                        text = "Used Today",
                        style = AgyaWidgetTypography.labelSmall.copy(
                            color = GlanceTheme.colors.onSecondaryContainer,
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1,
                        modifier = GlanceModifier.defaultWeight()
                    )
                    if (hasUsage) {
                        Text(
                            text = "${dailyCounters.turnCount}t",
                            style = AgyaWidgetTypography.labelSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                }

                Spacer(GlanceModifier.height(3.dp))

                when {
                    !snapshot.setupCompleted && !hasUsage -> {
                        Text(
                            text = "Finish setup",
                            style = AgyaWidgetTypography.titleSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                        Text(
                            text = "Track daily tokens",
                            style = AgyaWidgetTypography.labelSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer
                            ),
                            maxLines = 1
                        )
                    }
                    !isAuthenticated && !hasUsage -> {
                        Text(
                            text = "Sign in to track",
                            style = AgyaWidgetTypography.titleSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                        Text(
                            text = "Daily tokens & turns",
                            style = AgyaWidgetTypography.labelSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer
                            ),
                            maxLines = 1
                        )
                    }
                    !hasUsage -> {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = "0",
                                style = AgyaWidgetTypography.monoMetricHero.copy(
                                    fontSize = 17.sp,
                                    color = GlanceTheme.colors.onSecondaryContainer
                                ),
                                maxLines = 1
                            )
                            Text(
                                text = " tok",
                                style = AgyaWidgetTypography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    color = GlanceTheme.colors.onSecondaryContainer
                                ),
                                maxLines = 1
                            )
                        }
                        Text(
                            text = "No usage today",
                            style = AgyaWidgetTypography.labelSmall.copy(
                                color = GlanceTheme.colors.onSecondaryContainer
                            ),
                            maxLines = 1
                        )
                    }
                    else -> {
                        Row(
                            modifier = GlanceModifier.semantics {
                                contentDescription = "${dailyCounters.totalTokens} tokens used today across ${dailyCounters.turnCount} turns"
                            },
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = formatCompactCount(dailyCounters.totalTokens),
                                style = AgyaWidgetTypography.monoMetricHero.copy(
                                    fontSize = 17.sp,
                                    color = GlanceTheme.colors.onSecondaryContainer
                                ),
                                maxLines = 1
                            )
                            Text(
                                text = " tok",
                                style = AgyaWidgetTypography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    color = GlanceTheme.colors.onSecondaryContainer
                                ),
                                maxLines = 1
                            )
                        }
                        Spacer(GlanceModifier.height(4.dp))
                        Box(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(ColorProvider(R.color.widget_preview_outline))
                        ) {}
                        Spacer(GlanceModifier.height(4.dp))
                        Row(
                            modifier = GlanceModifier
                                .fillMaxWidth()
                                .semantics {
                                    contentDescription = "Input ${dailyCounters.inputTokens} tokens, Output ${dailyCounters.outputTokens} tokens, Thinking ${dailyCounters.thinkingTokens} tokens"
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TokenBreakdownCell(
                                label = "In",
                                count = dailyCounters.inputTokens,
                                modifier = GlanceModifier.defaultWeight()
                            )
                            Box(
                                modifier = GlanceModifier
                                    .width(1.dp)
                                    .height(22.dp)
                                    .background(ColorProvider(R.color.widget_preview_outline))
                            ) {}
                            TokenBreakdownCell(
                                label = "Out",
                                count = dailyCounters.outputTokens,
                                modifier = GlanceModifier.defaultWeight()
                            )
                            Box(
                                modifier = GlanceModifier
                                    .width(1.dp)
                                    .height(22.dp)
                                    .background(ColorProvider(R.color.widget_preview_outline))
                            ) {}
                            TokenBreakdownCell(
                                label = "Thk",
                                count = dailyCounters.thinkingTokens,
                                modifier = GlanceModifier.defaultWeight()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun M3QuotaWindowRow(
    shortLabel: String,
    spokenLabel: String,
    window: WidgetQuotaWindow?,
    isAuthenticated: Boolean,
    isWide4x2: Boolean,
    trackArgb: Int,
    nominalActiveArgb: Int,
    warningArgb: Int,
    errorArgb: Int
) {
    val hasQuota = isAuthenticated && window != null && window.hasValidQuota
    val fraction = if (hasQuota) window!!.remainingFraction.coerceIn(0f, 1f) else 0f
    val percentInt = if (hasQuota) window!!.remainingPercentInt else 0
    val isExhausted = hasQuota && (fraction <= 0f || percentInt <= 0)
    val isLow = hasQuota && !isExhausted && percentInt in 1..25

    val resetCompact = if (hasQuota) {
        formatCompactResetCountdown(window!!.resetsAtEpochMs).ifBlank {
            if (isExhausted) "0%" else "--"
        }
    } else {
        "--"
    }

    val activeArgb = when {
        !hasQuota -> trackArgb
        isExhausted -> errorArgb
        isLow -> warningArgb
        else -> nominalActiveArgb
    }

    val barHeight = if (isWide4x2) 8.dp else 7.dp
    val barBitmap = remember(fraction, hasQuota, isExhausted, isWide4x2, trackArgb, activeArgb) {
        renderM3LinearBarBitmap(
            fraction = fraction,
            hasQuota = hasQuota,
            isExhausted = isExhausted,
            isWide4x2 = isWide4x2,
            trackColorArgb = trackArgb,
            activeColorArgb = activeArgb
        )
    }

    val rowSemanticDesc = if (hasQuota) {
        "$spokenLabel: $percentInt percent remaining, resets $resetCompact"
    } else {
        "$spokenLabel: unavailable"
    }

    Column(
        modifier = GlanceModifier
            .fillMaxWidth()
            .semantics { contentDescription = rowSemanticDesc }
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isExhausted || isLow) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_error),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (isExhausted) GlanceTheme.colors.error else AgyaWidgetColors.warning.accent
                    ),
                    modifier = GlanceModifier.size(11.dp)
                )
                Spacer(GlanceModifier.width(3.dp))
            }
            Text(
                text = shortLabel,
                style = AgyaWidgetTypography.labelSmall.copy(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = if (isWide4x2) 11.sp else 10.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                text = if (hasQuota) "$percentInt%" else "--%",
                style = AgyaWidgetTypography.labelMedium.copy(
                    color = when {
                        isExhausted -> GlanceTheme.colors.error
                        isLow -> AgyaWidgetColors.warning.accent
                        hasQuota -> GlanceTheme.colors.onSurface
                        else -> GlanceTheme.colors.onSurfaceVariant
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = if (isWide4x2) 13.sp else 12.sp
                ),
                maxLines = 1
            )
            Spacer(GlanceModifier.defaultWeight())
            Text(
                text = resetCompact,
                style = AgyaWidgetTypography.labelSmall.copy(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
        Spacer(GlanceModifier.height(3.dp))
        Image(
            provider = ImageProvider(barBitmap),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier
                .fillMaxWidth()
                .height(barHeight)
        )
    }
}

@Composable
private fun TokenBreakdownCell(
    label: String,
    count: Long,
    modifier: GlanceModifier = GlanceModifier
) {
    Column(
        modifier = modifier.padding(horizontal = 1.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = AgyaWidgetTypography.labelSmall.copy(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontWeight = FontWeight.Medium,
                fontSize = 10.sp
            ),
            maxLines = 1
        )
        Text(
            text = formatCompactCount(count),
            style = AgyaWidgetTypography.labelSmall.copy(
                color = GlanceTheme.colors.onSecondaryContainer,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp
            ),
            maxLines = 1
        )
    }
}

/**
 * Renders a 4x-supersampled Material 3 rounded linear progress indicator with a subtle
 * track and active indicator pill, plus a stop-indicator dot on the track end.
 */
private fun renderM3LinearBarBitmap(
    fraction: Float,
    hasQuota: Boolean,
    isExhausted: Boolean,
    isWide4x2: Boolean,
    trackColorArgb: Int,
    activeColorArgb: Int
): Bitmap {
    val scale = 4f
    val targetWidthDp = if (isWide4x2) 110f else 96f
    val targetHeightDp = if (isWide4x2) 8f else 7f

    val widthPx = (targetWidthDp * scale).toInt()
    val heightPx = (targetHeightDp * scale).toInt()
    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val radius = heightPx / 2f

    val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (trackColorArgb and 0x00FFFFFF) or (0x45 shl 24)
    }
    canvas.drawRoundRect(
        RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()),
        radius,
        radius,
        trackPaint
    )

    if (hasQuota && !isExhausted) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped > 0f) {
            val fillWidth = (widthPx * clamped)
                .coerceAtLeast(heightPx.toFloat())
                .coerceAtMost(widthPx.toFloat())
            val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = activeColorArgb
            }
            canvas.drawRoundRect(
                RectF(0f, 0f, fillWidth, heightPx.toFloat()),
                radius,
                radius,
                activePaint
            )
        }
    } else if (isExhausted) {
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = activeColorArgb
        }
        canvas.drawCircle(radius, radius, radius * 0.75f, dotPaint)
    }

    return bitmap
}
