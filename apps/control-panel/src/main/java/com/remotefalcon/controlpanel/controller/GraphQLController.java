package com.remotefalcon.controlpanel.controller;

import com.remotefalcon.controlpanel.util.PendingPsaOverride;
import com.remotefalcon.controlpanel.aop.RequiresAccess;
import com.remotefalcon.controlpanel.aop.RequiresAdminAccess;
import com.remotefalcon.controlpanel.response.MfaEnrollment;
import com.remotefalcon.controlpanel.response.MfaKeyRotationResult;
import com.remotefalcon.controlpanel.response.MfaRecoveryCodes;
import com.remotefalcon.controlpanel.response.NetworkIp;
import com.remotefalcon.controlpanel.response.RotateShowTokenResponse;
import com.remotefalcon.controlpanel.response.ShowsOnAMapResult;
import com.remotefalcon.library.documents.Notification;
import com.remotefalcon.library.documents.Show;
import com.remotefalcon.library.models.*;
import com.remotefalcon.controlpanel.response.dashboard.DashboardLiveStatsResponse;
import com.remotefalcon.controlpanel.response.dashboard.DashboardStatsResponse;
import com.remotefalcon.controlpanel.service.DashboardService;
import com.remotefalcon.controlpanel.service.GraphQLMutationService;
import com.remotefalcon.controlpanel.service.GraphQLQueryService;
import com.remotefalcon.controlpanel.service.LaunchExternalEditorService;
import com.remotefalcon.controlpanel.service.MfaService;
import lombok.RequiredArgsConstructor;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class GraphQLController {
    private final GraphQLMutationService graphQLMutationService;
    private final GraphQLQueryService graphQLQueryService;
    private final DashboardService dashboardService;
    private final LaunchExternalEditorService launchExternalEditorService;
    private final MfaService mfaService;

    /********
    Mutations
     ********/
    @MutationMapping
    public Boolean signUp(@Argument String firstName, @Argument String lastName, @Argument String showName,
                          @Argument Boolean marketingOptIn) {
        return graphQLMutationService.signUp(firstName, lastName, showName, marketingOptIn);
    }

    @MutationMapping
    public Boolean forgotPassword(@Argument String email) {
        return graphQLMutationService.forgotPassword(email);
    }

    @MutationMapping
    public Boolean verifyEmail(@Argument String showToken) {
        return graphQLMutationService.verifyEmail(showToken);
    }

    // No @RequiresAccess: the caller presents a scoped password-reset token
    // (rejected by isJwtValid as a session), which resetPassword validates
    // itself via authUtil.validatePasswordResetToken — mirroring verifyMfa.
    @MutationMapping
    public Boolean resetPassword() {
        return this.graphQLMutationService.resetPassword();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updatePassword() {
        return this.graphQLMutationService.updatePassword();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updateUserProfile(@Argument UserProfile userProfile) {
        return this.graphQLMutationService.updateUserProfile(userProfile);
    }

    // PRD-013 P0-1 — marketing/lifecycle email consent toggle (Account
    // Settings). Only true permits syncing email to PostHog client-side.
    @MutationMapping
    @RequiresAccess
    public Boolean updateEmailPreference(@Argument Boolean marketingOptIn) {
        return this.graphQLMutationService.updateEmailPreference(marketingOptIn);
    }

    @MutationMapping
    @RequiresAccess
    public ApiAccess requestApiAccess() {
        return this.graphQLMutationService.requestApiAccess();
    }

    @MutationMapping
    @RequiresAccess
    public String refreshApiSecret() {
        return this.graphQLMutationService.refreshApiSecret();
    }

    /**
     * Rotate the show's FPP-plugin credential ({@code showToken}) and
     * re-issue the session JWT in the same payload — the caller's current
     * JWT carries the old token as its identity claim and is invalid the
     * moment the rotation persists. See
     * {@link GraphQLMutationService#rotateShowToken()}.
     */
    @MutationMapping
    @RequiresAccess
    public RotateShowTokenResponse rotateShowToken() {
        return this.graphQLMutationService.rotateShowToken();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean deleteAccount() {
        return this.graphQLMutationService.deleteAccount();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updateShow(@Argument String email, @Argument String showName) {
        return this.graphQLMutationService.updateShow(email, showName);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updatePreferences(@Argument Preference preferences) {
        return this.graphQLMutationService.updatePreferences(preferences);
    }

    @MutationMapping
    @RequiresAccess
    public List<ViewerPage> updatePages(@Argument List<ViewerPage> pages) {
        return this.graphQLMutationService.updatePages(pages);
    }

    /**
     * Mint a launch URL handing the show owner off to RF Page Builder for
     * the named viewer page. Returns the full {@code https://rfpagebuilder
     * .com/launch?token=<jwt>} URL; the UI does {@code window.location
     * .assign(url)}. See {@link LaunchExternalEditorService}.
     *
     * <p>{@code pageId} is a String at the GraphQL boundary because the
     * schema doesn't define a UUID scalar; the service parses + validates.
     */
    @MutationMapping
    @RequiresAccess
    public String launchExternalEditor(@Argument String pageId) {
        return this.launchExternalEditorService.mintLaunchUrl(pageId);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updatePsaSequences(@Argument List<PsaSequence> psaSequences) {
        return this.graphQLMutationService.updatePsaSequences(psaSequences);
    }

    // PSA-v2 PR-5 (Q1) — per-PSA enabled toggle. Targeted mutation
    // instead of a wholesale updatePsaSequences write because the
    // Special Roles tab toggles a single row at a time.
    @MutationMapping
    @RequiresAccess
    public Boolean updatePsaEnabled(@Argument String name, @Argument Boolean enabled) {
        return this.graphQLMutationService.updatePsaEnabled(name, enabled);
    }

    // PSA-v2 PR-5 (Q7) — operator pick of the next PSA. Null/empty
    // clears the pending override.
    @MutationMapping
    @RequiresAccess
    public Boolean setNextPsaOverride(@Argument String name) {
        return this.graphQLMutationService.setNextPsaOverride(name);
    }

    // #167 — force any active song to play next, stat-neutral. Null cancels.
    @MutationMapping
    @RequiresAccess
    public Boolean forceNextSong(@Argument String name) {
        return this.graphQLMutationService.forceNextSong(name);
    }

    // PSA-v2 PR-5 (Q6) — leader sequence dropdowns on the Special
    // Roles tab. Each leader has its own mutation so the UI can save
    // the two fields independently without re-sending the other.
    @MutationMapping
    @RequiresAccess
    public Boolean setRequestLeaderSequence(@Argument String name) {
        return this.graphQLMutationService.setRequestLeaderSequence(name);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean setVoteLeaderSequence(@Argument String name) {
        return this.graphQLMutationService.setVoteLeaderSequence(name);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updateSequences(@Argument List<Sequence> sequences) {
        return this.graphQLMutationService.updateSequences(sequences);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updateSequenceGroups(@Argument List<SequenceGroup> sequenceGroups) {
        return this.graphQLMutationService.updateSequenceGroups(sequenceGroups);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean updateCategories(@Argument List<Category> categories) {
        return this.graphQLMutationService.updateCategories(categories);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean playSequenceFromControlPanel(@Argument Sequence sequence) {
        return this.graphQLMutationService.playSequenceFromControlPanel(sequence);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean deleteSingleRequest(@Argument Integer position) {
        return this.graphQLMutationService.deleteSingleRequest(position);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean deleteAllRequests() {
        return this.graphQLMutationService.deleteAllRequests();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean resetAllVotes() {
        return this.graphQLMutationService.resetAllVotes();
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean adminUpdateShow(@Argument Show show) {
        return this.graphQLMutationService.adminUpdateShow(show);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean deleteNowPlaying() {
        return this.graphQLMutationService.deleteNowPlaying();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean purgeStats() {
        return this.graphQLMutationService.purgeStats();
    }

    @MutationMapping
    @RequiresAccess
    public Boolean deleteStatsWithinRange(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return this.graphQLMutationService.deleteStatsWithinRange(startDate, endDate, timezone);
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean createNotification(@Argument Notification notification) {
        return this.graphQLMutationService.createNotification(notification);
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean createNotificationForUser(@Argument Notification notification, @Argument String showSubdomain) {
        return this.graphQLMutationService.createNotificationForUser(notification, showSubdomain);
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean deleteNotification(@Argument String uuid) {
        return this.graphQLMutationService.deleteNotification(uuid);
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean updateNotification(@Argument String uuid, @Argument Notification notification) {
        return this.graphQLMutationService.updateNotification(uuid, notification);
    }

    @MutationMapping
    @RequiresAccess
    public MfaEnrollment startMfaEnrollment() {
        return this.mfaService.startMfaEnrollment();
    }

    @MutationMapping
    @RequiresAccess
    public MfaRecoveryCodes confirmMfaEnrollment(@Argument String code) {
        return this.mfaService.confirmMfaEnrollment(code);
    }

    @MutationMapping
    @RequiresAccess
    public Boolean disableMfa(@Argument String code) {
        return this.mfaService.disableMfa(code);
    }

    @MutationMapping
    @RequiresAccess
    public MfaRecoveryCodes regenerateRecoveryCodes(@Argument String code) {
        return this.mfaService.regenerateRecoveryCodes(code);
    }

    @MutationMapping
    @RequiresAdminAccess
    public Boolean adminResetMfa(@Argument String showSubdomain) {
        return this.mfaService.adminResetMfa(showSubdomain);
    }

    @MutationMapping
    @RequiresAdminAccess
    public MfaKeyRotationResult adminRotateMfaKeys(@Argument Boolean dryRun) {
        return this.mfaService.adminRotateMfaKeys(Boolean.TRUE.equals(dryRun));
    }



    /*******
     Queries
     *******/
    @QueryMapping
    public Show signIn() {
        return graphQLQueryService.signIn();
    }

    // Public resolver (no @RequiresAccess): authenticates via the 5-minute
    // MFA-pending challenge token in the Bearer header, which every
    // protected resolver rejects. See AuthUtil.validateMfaPendingToken.
    @QueryMapping
    public Show verifyMfa(@Argument String code) {
        return mfaService.verifyMfa(code);
    }

    // 2FA PRD §7.4 — the ONLY MFA data the GraphQL Show type exposes.
    // The MfaConfig itself (encrypted secret, hashed recovery codes) is
    // never schema-reachable.
    @SchemaMapping(typeName = "Show", field = "mfaEnabled")
    public Boolean mfaEnabled(Show show) {
        return show.getMfa() != null && Boolean.TRUE.equals(show.getMfa().getEnabled());
    }

    // #212 — the owner's "Play next" PSA that hasn't played yet, read from the
    // queued row. nextPsaOverride is cleared when the PSA is queued, so the UI
    // can't use it to show the pending chip / Cancel.
    @SchemaMapping(typeName = "Show", field = "pendingPsaOverride")
    public String pendingPsaOverride(Show show) {
        return PendingPsaOverride.name(show);
    }

    @QueryMapping
    @RequiresAdminAccess
    public Show impersonateShow(@Argument String showSubdomain) {
        return graphQLQueryService.impersonateShow(showSubdomain);
    }

    @QueryMapping
    @RequiresAdminAccess
    public List<String> getShowsAutoSuggest(@Argument String showName) {
        return graphQLQueryService.getShowsAutoSuggest(showName);
    }

    @QueryMapping
    public Show verifyPasswordResetLink(@Argument String passwordResetLink) {
        return graphQLQueryService.verifyPasswordResetLink(passwordResetLink);
    }

    @QueryMapping
    @RequiresAccess()
    public Show getShow() {
        return graphQLQueryService.getShow();
    }

    // #211 "Exclude this network": the caller's public IP and the rule that
    // covers their network. Read-only.
    @QueryMapping
    @RequiresAccess()
    public NetworkIp currentNetworkIp() {
        return graphQLQueryService.currentNetworkIp();
    }

    @QueryMapping
    @RequiresAccess()
    public DashboardStatsResponse dashboardStats(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return dashboardService.dashboardStats(startDate, endDate, timezone);
    }

    @QueryMapping
    @RequiresAccess()
    public DashboardLiveStatsResponse dashboardLiveStats(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return dashboardService.dashboardLiveStats(startDate, endDate, timezone);
    }

    @QueryMapping
    @RequiresAccess()
    public com.remotefalcon.controlpanel.response.dashboard.DashboardHourlyStatsResponse dashboardStatsByHour(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return dashboardService.dashboardStatsByHour(startDate, endDate, timezone);
    }

    @QueryMapping
    @RequiresAccess()
    public com.remotefalcon.controlpanel.response.dashboard.ViewerSessionsResponse viewerSessions(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return dashboardService.viewerSessions(startDate, endDate, timezone);
    }

    // V15 — request → play conversion funnel for the Sequences analytics tab.
    @QueryMapping
    @RequiresAccess()
    public com.remotefalcon.controlpanel.response.dashboard.RequestConversionResponse requestConversion(@Argument Long startDate, @Argument Long endDate, @Argument String timezone) {
        return dashboardService.requestConversion(startDate, endDate, timezone);
    }

    // V16 — PSA effectiveness panel for the Sequences analytics tab.
    @QueryMapping
    @RequiresAccess()
    public com.remotefalcon.controlpanel.response.dashboard.PsaEffectivenessResponse psaEffectiveness(@Argument String timezone) {
        return dashboardService.psaEffectiveness(timezone);
    }

    // PUBLIC — no @RequiresAccess. Anyone with the show's wrappedShareToken
    // (a CSPRNG-random capability URL) can pull the season summary. The
    // token IS the credential; subdomain enumeration is not a route here.
    @QueryMapping
    public com.remotefalcon.controlpanel.response.dashboard.WrappedSummaryResponse wrappedSummary(
            @Argument String token,
            @Argument String season,
            @Argument Integer year,
            @Argument String timezone) {
        return dashboardService.wrappedSummary(token, season, year, timezone);
    }

    // PUBLIC — no @RequiresAccess. Powers the public /map page. Only shows
    // that opted into PUBLIC visibility (preferences.showOnMapPublic) are
    // returned, coordinates are rounded to ~11 m in the service, and the
    // result is cached in-memory for 5 minutes so anonymous traffic can't
    // hammer Mongo. Partial indexes idx_showOnMap / idx_showOnMapPublic back
    // the shared repo query.
    @QueryMapping
    public ShowsOnAMapResult showsOnAMap() {
        return graphQLQueryService.showsOnAMap();
    }

    // Members map (dashboard Shows Map page): union of both opt-in tiers —
    // preferences.showOnMap (visible to logged-in RF users only) plus
    // showOnMapPublic. Same coordinate rounding; operators are still
    // strangers to each other.
    @QueryMapping
    @RequiresAccess
    public ShowsOnAMapResult showsOnAMapForUsers() {
        return graphQLQueryService.showsOnAMapForUsers();
    }

    @QueryMapping
    @RequiresAdminAccess
    public Show getShowByShowName(@Argument String showName) {
        return graphQLQueryService.getShowByShowName(showName);
    }

    @QueryMapping
    @RequiresAdminAccess
    public Show getShowByEmail(@Argument String email) {
        return graphQLQueryService.getShowByEmail(email);
    }

    @QueryMapping
    @RequiresAccess
    public List<NotificationModel> getNotifications() {
        return this.graphQLQueryService.getNotifications();
    }

    @QueryMapping
    @RequiresAdminAccess
    public NotificationPage listAdminNotifications(@Argument Integer offset, @Argument Integer limit) {
        return this.graphQLQueryService.listAdminNotifications(offset, limit);
    }

}
