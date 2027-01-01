package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.profileSigninReplyIsUsable
import io.github.lswlc33.zeehocoui.data.profileSocialReplyIsUsable
import io.github.lswlc33.zeehocoui.resources.*
import org.jetbrains.compose.resources.stringResource
import io.github.lswlc33.zeehocoui.ui.formatHomeLocalDateTime
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPreviewNotice
import androidx.compose.ui.graphics.ImageBitmap

/** Optional native image acquisition; shared social UI owns identity and presentation. */
public interface ProfileSocialImageHost {
    suspend fun loadProfileSocialImage(url: String): ImageBitmap?
}

public interface ProfileSocialAvatarHost : ProfileSocialImageHost {
    suspend fun loadProfileSocialAvatar(url: String): ImageBitmap?
    override suspend fun loadProfileSocialImage(url: String): ImageBitmap? = loadProfileSocialAvatar(url)
}

/** Complete Android profile hierarchy for a host that only owns state and navigation. */
@Composable
public fun SharedProfileHost(
    state: AppState,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    overlays: @Composable () -> Unit = {},
    onStatClick: ((String) -> Unit)? = null,
    onAppSettings: () -> Unit = { onOpen("app_settings") },
    androidFeaturesAvailable: Boolean = true,
    tasksAvailable: Boolean = androidFeaturesAvailable,
    iosDiagnosticsEnabled: Boolean = false,
    onOpenDiagnostics: (() -> Unit)? = null,
    avatar: (@Composable (Modifier) -> Unit)? = null,
    updateModel: ProfileUpdateModel = ProfileUpdateModel(),
    updateActions: ProfileUpdateActions = ProfileUpdateActions(),
) {
    // A local sheet belongs to this exact account/vehicle frame, never to a route.
    var socialKind by remember(state.currentAccountId, state.selectedVin, state.selectedVehicleAccountId,
        state.accountEpoch, state.vehicleEpoch) { mutableStateOf<String?>(null) }
    val account = state.account
    val label = account?.name?.takeIf { it.isNotBlank() }
        ?: account?.confirmedName?.takeIf { it.isNotBlank() }
        ?: account?.let { stringResource(Res.string.profile_shared_current_account) }.orEmpty()
    val previewTime = remember { kotlin.time.Clock.System.now().toEpochMilliseconds() }
    val preview = profileFirstRunPreview(
        state, stringResource(Res.string.profile_preview_user), stringResource(Res.string.profile_preview_signature),
        stringResource(Res.string.home_dashboard_preview_vehicle),
        formatHomeLocalDateTime(previewTime, "yyyy-MM"),
        formatHomeLocalDateTime(previewTime + 180L * 86_400_000L, "yyyy-MM-dd"),
        stringResource(Res.string.bsh_duration_hours_minutes, 7, 6),
    )
    val port = LocalProfileHostPort.current
    val repository = port.repository
    val focused = LocalWindowInfo.current.isWindowFocused
    val localDate = formatHomeLocalDateTime(kotlin.time.Clock.System.now().toEpochMilliseconds(), "yyyy-MM-dd")
    val identity = state.profileIdentity()
    val month = localDate.take(7)
    var profileRefreshGeneration by remember(repository, identity) { mutableIntStateOf(0) }
    var profileRefreshing by remember(repository, identity) { mutableStateOf(false) }
    var socialPageRequest by remember(repository, identity, socialKind) { mutableStateOf(ProfileSocialPageRequest(1)) }
    var socialRequestGeneration by remember(repository, identity, socialKind) { mutableIntStateOf(0) }
    var socialRequestLoading by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialRequestFailed by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialRequestFailedPage by remember(repository, identity, socialKind) { mutableStateOf<Int?>(null) }
    var socialRequestFailedCursor by remember(repository, identity, socialKind) { mutableStateOf("") }
    var socialRequestAuthRequired by remember(repository, identity, socialKind) { mutableStateOf(false) }
    var socialSheetActive by remember(identity, socialKind) { mutableStateOf(true) }
    var growthSheetShown by remember(identity) { mutableStateOf(false) }
    var badgeSheetShown by remember(identity) { mutableStateOf(false) }
    var badgeDetailId by remember(identity) { mutableStateOf<String?>(null) }
    var badgeDetailFamily by remember(identity) { mutableStateOf("") }
    val currentFocus = rememberUpdatedState(focused)
    // Focus gates request start, while identity/month/generation own retained profile data.
    LaunchedEffect(repository, identity, month, profileRefreshGeneration) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { activeFocus ->
            if (!activeFocus || preview != null || account == null || repository?.featureIdentityCurrent(identity) != true) return@collectLatest
            profileRefreshing = true
            try { repository.refreshProfile(month) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Individual unavailable readings stay unknown and can be retried. */ }
            finally { profileRefreshing = false }
        }
    }
    // Focus gates request start, while identity/sheet/generation own social request state.
    LaunchedEffect(repository, identity, month, socialKind, socialRequestGeneration, socialSheetActive) {
        snapshotFlow { currentFocus.value }.distinctUntilChanged().collectLatest { activeFocus ->
            val kind = socialKind ?: return@collectLatest
            if (!activeFocus || !socialSheetActive || kind !in setOf("signin", "posts", "fans", "follows") || preview != null || account == null) return@collectLatest
            val activeRepository = repository ?: return@collectLatest
            if (!profileSocialRequestAllowed(activeFocus, socialSheetActive, activeRepository.featureIdentityCurrent(identity))) return@collectLatest
            val generation = socialRequestGeneration
            val request = socialPageRequest
            socialRequestLoading = true
            try {
                val reply = if (kind == "signin") activeRepository.refreshProfileSignin(month)
                    else activeRepository.refreshProfileSocial(kind, request.page, request.cursor)
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    val succeeded = if (kind == "signin") profileSigninReplyIsUsable(reply, account.userid)
                        else profileSocialReplyIsUsable(kind, reply, account.userid)
                    socialRequestFailed = !succeeded
                    socialRequestFailedPage = if (succeeded) null else request.page
                    socialRequestFailedCursor = if (succeeded) "" else request.cursor
                    socialRequestAuthRequired = reply.auth
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    socialRequestFailed = true
                    socialRequestFailedPage = request.page
                    socialRequestFailedCursor = request.cursor
                    socialRequestAuthRequired = false
                }
            } finally {
                if (generation == socialRequestGeneration && activeRepository.featureIdentityCurrent(identity)) {
                    socialRequestLoading = false
                }
            }
        }
    }
    // 面板开关要在独立小组件里读取（见 ProfileSheetPrefetch）：
    // 直接在 SharedProfileHost 里当 key 会让整个「我的」页随每次开关重组，
    // 关闭时主线程分配 24MB 垃圾触发 Sticky GC，实测返回卡约 180ms。
    ProfileSheetPrefetch(
        state = state,
        repository = repository,
        identity = identity,
        focused = focused,
        hasPreview = preview != null,
        hasAccount = account != null,
        growthShown = { growthSheetShown },
        badgeShown = { badgeSheetShown },
        badgeDetailId = { badgeDetailId },
    )
    val requestSocialPage: (Int, String) -> Unit = { page, cursor ->
        if (!socialRequestLoading && account != null && preview == null &&
            profileSocialRequestAllowed(focused, socialSheetActive, repository?.featureIdentityCurrent(identity) == true)) {
            socialPageRequest = ProfileSocialPageRequest(page, cursor)
            socialRequestFailed = false
            socialRequestFailedPage = null
            socialRequestFailedCursor = ""
            socialRequestAuthRequired = false
            socialRequestLoading = true
            socialRequestGeneration++
        }
    }
    val credentialPresent = account?.token?.isNotBlank() == true
    val credentialPresentLabel = stringResource(Res.string.profile_truth_credential_present)
    // 缓存资料模型：面板开关等局部状态变化引发的重组不再重解析全部接口 JSON（实测主线程 15~20ms 尖峰）。
    val model = remember(state, label, localDate, credentialPresent, credentialPresentLabel) {
        preview ?: profileModelFromResponses(
            state, label, credentialPresent = credentialPresent,
            credentialPresentLabel = credentialPresentLabel, localDate = localDate,
        )
    }
    val updates = rememberProfileUpdates(port, identity, focused)
    SharedProfilePage(
        model = if (preview != null) model else model.copy(background = rememberProfileBackgroundModel(state)),
        notices = { if (preview != null) HomeDashboardPreviewNotice(stringResource(Res.string.home_dashboard_preview_notice)) },
        batteryValues = {
            if (preview != null) ProfileFirstRunBatteryPair()
            else io.github.lswlc33.zeehocoui.battery.BatteryHealthValues(
                io.github.lswlc33.zeehocoui.ui.rememberBatteryHealthAnalysis(repository, state),
            )
        },
        onOpen = onOpen,
        onStatClick = onStatClick ?: { kind ->
            if (isProfileSocialKind(kind)) socialKind = kind else onOpen(kind)
        },
        onGrowthClick = { if (account != null && preview == null) growthSheetShown = true },
        onBadgeClick = { if (account != null && preview == null) badgeSheetShown = true },
        onAppSettings = onAppSettings,
        androidFeaturesAvailable = androidFeaturesAvailable,
        tasksAvailable = tasksAvailable,
        iosDiagnosticsEnabled = iosDiagnosticsEnabled,
        onOpenDiagnostics = onOpenDiagnostics,
        modifier = modifier,
        refreshing = refreshing || profileRefreshing,
        onRefresh = if (onRefresh != null || repository != null) {
            { profileRefreshGeneration++; onRefresh?.invoke() }
        } else null,
        bottomBar = bottomBar,
        actions = actions,
        overlays = {
            overlays()
            SharedProfileGrowthSheet(state, model.growth, growthSheetShown, onDismiss = { growthSheetShown = false })
            SharedProfileBadgeSheet(
                state = state, badges = model.badges, shown = badgeSheetShown,
                onDismiss = { badgeSheetShown = false; badgeDetailFamily = "" },
                onBadgeClick = { id ->
                    badgeDetailFamily = model.badges.firstOrNull { it.badgeId == id }?.name.orEmpty()
                    badgeSheetShown = false
                    badgeDetailId = id
                },
            )
            SharedProfileBadgeDetailSheet(
                state = state,
                badge = model.badges.firstOrNull { it.badgeId == badgeDetailId }
                    ?: model.badges.firstOrNull { badgeDetailFamily.isNotBlank() && it.name == badgeDetailFamily },
                shown = badgeDetailId != null,
                onDismiss = {
                    badgeDetailId = null
                    badgeDetailFamily = ""
                    if (account != null && preview == null) badgeSheetShown = true
                },
            )
            socialKind?.let { kind ->
                val canRequestSocial = repository != null && account != null && preview == null &&
                    profileSocialRequestAllowed(focused, socialSheetActive, repository.featureIdentityCurrent(identity))
                SharedProfileSocialSheet(
                    state = state,
                    kind = kind,
                    onDismiss = { socialKind = null },
                    onDismissStarted = {
                        socialSheetActive = false
                        socialRequestLoading = false
                        socialRequestGeneration++
                    },
                    loading = socialRequestLoading,
                    loadingPage = socialPageRequest.page,
                    requestFailed = socialRequestFailed,
                    failedPage = socialRequestFailedPage,
                    failedCursor = socialRequestFailedCursor,
                    requestAuthRequired = socialRequestAuthRequired,
                    onRetry = if (canRequestSocial && kind in setOf("signin", "posts", "fans", "follows")) {
                        { requestSocialPage(1, "") }
                    } else null,
                    onLoadMore = if (canRequestSocial && kind in setOf("posts", "fans", "follows")) { page, cursor -> requestSocialPage(page, cursor) } else null,
                )
            }
        },
        avatar = avatar ?: { avatarModifier -> ProfileRemoteAvatar(identity, account != null, model.user?.avatarUrl.orEmpty(), avatarModifier) },
        updateModel = if (port.updatesAvailable) updates.model else updateModel,
        updateActions = if (port.updatesAvailable) updates.actions else updateActions,
    )
}

/**
 * 面板开关触发的详情预取。开关状态通过 lambda 传入并只在这个小组件的重组作用域里读取，
 * 避免 SharedProfileHost 整页随面板开关重组。
 */
@Composable
private fun ProfileSheetPrefetch(
    state: AppState,
    repository: AppRepository?,
    identity: AppFeatureIdentity,
    focused: Boolean,
    hasPreview: Boolean,
    hasAccount: Boolean,
    growthShown: () -> Boolean,
    badgeShown: () -> Boolean,
    badgeDetailId: () -> String?,
) {
    val growth = growthShown()
    val badge = badgeShown()
    val detailId = badgeDetailId()
    // 每个徽章详情每个会话只补拉一次：这批接口回包的 live 不是 true，
    // 之前每次打开面板都会重发 27 个请求，回包还让整页反复重解析模型（实测关闭时 67MB 垃圾触发 Sticky GC 卡 180ms）。
    val requestedBadgeDetails = remember(identity) { mutableSetOf<String>() }
    // v79：成长面板三连请求也改为「每个会话只拉一次」，连开面板不重复发；
    // 失败时不置位，下次打开还能重试。
    val growthRequested = remember(identity) { booleanArrayOf(false) }
    LaunchedEffect(repository, identity, focused, growth, detailId) {
        val activeRepository = repository ?: return@LaunchedEffect
        if (!focused || hasPreview || !hasAccount || activeRepository.featureIdentityCurrent(identity) != true) return@LaunchedEffect
        if (growth && !growthRequested[0]) {
            // 等弹出动画结束再拉取，避免回包触发的重组/重绘撞上动画掉帧。
            delay(500)
            growthRequested[0] = true
            var allOk = true
            try { activeRepository.callFeature(identity, "user_growth_statistic") } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { allOk = false }
            try { activeRepository.callFeature(identity, "user_growth_tasks") } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { allOk = false }
            try { activeRepository.callFeature(identity, "user_growth_detail") } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { allOk = false }
            if (!allOk) growthRequested[0] = false
        }
        val selectedBadge = detailId ?: return@LaunchedEffect
        // 同一徽章详情每个会话只补拉一次，连开不重复发。
        if (!requestedBadgeDetails.add(selectedBadge)) return@LaunchedEffect
        if (!growth) delay(450)
        try {
            activeRepository.callFeature(identity, "user_growth_badge_detail", params = mapOf("badgeId" to selectedBadge))
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { requestedBadgeDetails.remove(selectedBadge) }
    }
    LaunchedEffect(repository, identity, focused, badge) {
        val activeRepository = repository ?: return@LaunchedEffect
        if (!badge || !focused || hasPreview || !hasAccount || activeRepository.featureIdentityCurrent(identity) != true) return@LaunchedEffect
        // 等弹出动画结束再补拉目录详情：之前在这里一打开就连发最多 27 个请求，
        // 回包不断改写状态并让面板在动画期间反复重绘，实测整段弹出掉到 ~50fps。
        delay(800)
        if (!activeRepository.featureIdentityCurrent(identity)) return@LaunchedEffect
        // The vendor badge list only returns earned families; seed the known catalog via detail endpoints.
        for (entries in profileBadgeCatalog.chunked(6)) {
            coroutineScope {
                for (entry in entries) {
                    val responseKey = "user_growth_badge_detail:" + entry.badgeId
                    if (state.responses[responseKey]?.live == true) continue
                    if (!requestedBadgeDetails.add(entry.badgeId)) continue
                    launch {
                        try {
                            activeRepository.callFeature(identity, "user_growth_badge_detail", params = mapOf("badgeId" to entry.badgeId))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }
}
