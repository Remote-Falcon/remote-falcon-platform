package com.remotefalcon.controlpanel.service;

import com.mailersend.sdk.MailerSendResponse;
import com.remotefalcon.controlpanel.repository.NotificationRepository;
import com.remotefalcon.controlpanel.repository.ShowRepository;
import com.remotefalcon.controlpanel.response.RotateShowTokenResponse;
import com.remotefalcon.controlpanel.util.AuthUtil;
import com.remotefalcon.controlpanel.util.ClientUtil;
import com.remotefalcon.controlpanel.util.EmailUtil;
import com.remotefalcon.controlpanel.util.PendingPsaOverride;
import com.remotefalcon.controlpanel.util.PostHogUtil;
import com.remotefalcon.controlpanel.util.RandomUtil;
import com.remotefalcon.controlpanel.util.ShowNames;
import com.remotefalcon.library.documents.Notification;
import com.remotefalcon.library.documents.Show;
import com.remotefalcon.library.enums.NotificationType;
import com.remotefalcon.library.enums.ShowRole;
import com.remotefalcon.library.enums.StatusResponse;
import com.remotefalcon.library.enums.ViewerControlMode;
import com.remotefalcon.library.models.*;
import com.remotefalcon.library.util.IpMatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class GraphQLMutationService {
    private final EmailUtil emailUtil;
    private final AuthUtil authUtil;
    private final ShowRepository showRepository;
    private final NotificationRepository notificationRepository;
    private final ClientUtil clientUtil;
    private final ViewerPageService viewerPageService;
    private final MongoTemplate mongoTemplate;
    private final PostHogUtil postHogUtil;
    private final GraphQLQueryService graphQLQueryService;

    @Value("${auto-validate-email}")
    Boolean autoValidateEmail;

    public Boolean signUp(String firstName, String lastName, String showName, Boolean marketingOptIn) {
        if (!ShowNames.isValid(showName)) {
            throw new RuntimeException(ShowNames.INVALID_SHOW_NAME);
        }
        String showSubdomain = ShowNames.subdomainFor(showName);
        var request = this.authUtil.getCurrentRequest();
        String[] basicAuthCredentials = this.authUtil.getBasicAuthCredentials(request);
        String ipAddress = this.clientUtil.getClientIp(request);
        if (basicAuthCredentials != null) {
            String email = basicAuthCredentials[0];
            String password = basicAuthCredentials[1];
            if (this.showRepository.findByEmailCollation(email).isPresent()
                    || this.showRepository.findByShowSubdomain(showSubdomain).isPresent()) {
                throw new RuntimeException(StatusResponse.SHOW_EXISTS.name());
            }
            String showToken = this.validateShowToken(RandomUtil.generateToken(25));
            BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
            String hashedPassword = passwordEncoder.encode(password);

            Show newShow = this.createDefaultShowDocument(firstName, lastName, showName, email,
                    hashedPassword, showToken, showSubdomain, ipAddress, marketingOptIn);

            if(!autoValidateEmail) {
                MailerSendResponse emailResponse = this.emailUtil.sendSignUpEmail(newShow);
                if(emailResponse.responseStatusCode != 202) {
                    throw new RuntimeException(StatusResponse.EMAIL_CANNOT_BE_SENT.name());
                }
            }

            this.showRepository.save(newShow);
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    private Show createDefaultShowDocument(String firstName, String lastName, String showName,
                                           String email, String password, String showToken,
                                           String showSubdomain, String ipAddress, Boolean marketingOptIn) {
        String defaultPageHtml = Optional.ofNullable(this.fetchDefaultPageHtml()).orElse("");
        return Show.builder()
                // PRD-013 P0-1 — consent captured at signup. Null (old
                // clients / self-host builds that never render the checkbox)
                // stays null: "never asked" must remain distinguishable from
                // an explicit decline, and optInUpdatedAt only records real
                // consent decisions. Consent is still never assumed — every
                // consumer gates on marketingOptIn == true.
                .marketingOptIn(marketingOptIn)
                .optInUpdatedAt(marketingOptIn != null ? LocalDateTime.now() : null)
                .showToken(showToken)
                .email(email)
                .password(password)
                .showName(showName)
                .showSubdomain(showSubdomain)
                .userProfile(UserProfile.builder()
                        .firstName(firstName)
                        .lastName(lastName)
                        .facebookUrl(null)
                        .youtubeUrl(null)
                        .build())
                .emailVerified(this.autoValidateEmail)
                .createdDate(LocalDateTime.now())
                .lastLoginDate(LocalDateTime.now())
                .lastLoginIp(ipAddress)
                .expireDate(LocalDateTime.now().plusYears(2))
                .showRole(ShowRole.USER)
                .preferences(Preference.builder()
                        .viewerControlEnabled(false)
                        .viewerControlMode(ViewerControlMode.JUKEBOX)
                        .resetVotes(false)
                        .jukeboxDepth(0)
                        .showLatitude(0.0F)
                        .showLongitude(0.0F)
                        .allowedRadius(1.0F)
                        .checkIfVoted(false)
                        .checkIfRequested(false)
                        .psaEnabled(false)
                        .jukeboxRequestLimit(0)
                        .hideSequenceCount(0)
                        .makeItSnow(false)
                        .managePsa(false)
                        .sequencesPlayed(0)
                        .pageTitle(showName)
                        .build())
                .requests(new ArrayList<>())
                .stats(Stat.builder()
                        .jukebox(new ArrayList<>())
                        .page(new ArrayList<>())
                        .voting(new ArrayList<>())
                        .votingWin(new ArrayList<>())
                        .build())
                .pages(new ArrayList<>(Collections.singletonList(ViewerPage.builder()
                        .name("Default")
                        .active(true)
                        .html(defaultPageHtml)
                        .build())))
                .sequences(new ArrayList<>())
                .sequenceGroups(new ArrayList<>())
                .psaSequences(new ArrayList<>())
                .build();
    }

    private String fetchDefaultPageHtml() {
        try {
            RestTemplate restTemplate = new RestTemplate();
            return restTemplate.getForObject(
                    "https://raw.githubusercontent.com/Remote-Falcon/remote-falcon-page-templates/main/templates/the-og.html",
                    String.class);
        } catch (Exception ex) {
            return "";
        }
    }

    /**
     * Keep only the IP-list entries {@link IpMatcher} can evaluate, preserving
     * order. A null list stays null so "not supplied" and "emptied" remain
     * distinguishable to the caller.
     *
     * <p>#181: anything dropped is logged as one structured WARN per list,
     * naming the show and the rejected values, so a rule that vanished on save
     * leaves a record. The control panel checks the same grammar before saving
     * and tells the operator; this is the record for every other path in
     * (direct API calls, or drift between the two validators).
     */
    private Set<String> retainUsableIpRules(Show show, String field, Set<String> entries) {
        if (entries == null) {
            return null;
        }
        Set<String> kept = new LinkedHashSet<>();
        List<String> rejected = new ArrayList<>();
        for (String entry : entries) {
            if (entry == null) {
                continue;
            }
            String trimmed = entry.trim();
            if (IpMatcher.isValidRule(trimmed)) {
                kept.add(trimmed);
            } else if (!trimmed.isEmpty()) {
                rejected.add(trimmed);
            }
        }
        if (!rejected.isEmpty()) {
            log.warn("ip_rules_dropped show={} field={} count={} rejected={}",
                    show.getShowSubdomain(), field, rejected.size(), describeRejectedIpRules(rejected));
        }
        return kept;
    }

    private static final int MAX_LOGGED_IP_RULES = 20;
    private static final int MAX_LOGGED_IP_RULE_LENGTH = 64;

    /**
     * Render rejected entries for the log. They are caller-supplied text (the
     * API is reachable directly with a bearer token), so control characters
     * are replaced to keep one entry from forging extra log lines, and both
     * the entry length and the number listed are capped.
     */
    private static String describeRejectedIpRules(List<String> rejected) {
        StringBuilder out = new StringBuilder("[");
        int listed = Math.min(rejected.size(), MAX_LOGGED_IP_RULES);
        for (int i = 0; i < listed; i++) {
            String entry = rejected.get(i);
            if (entry.length() > MAX_LOGGED_IP_RULE_LENGTH) {
                entry = entry.substring(0, MAX_LOGGED_IP_RULE_LENGTH) + "...";
            }
            if (i > 0) {
                out.append(", ");
            }
            out.append('"').append(entry.replaceAll("\\p{Cntrl}", "?").replace("\"", "\\\"")).append('"');
        }
        if (rejected.size() > listed) {
            out.append(", +").append(rejected.size() - listed).append(" more");
        }
        return out.append(']').toString();
    }

    private String validateShowToken(String showToken) {
        Optional<Show> show = this.showRepository.findByShowToken(showToken);
        if(show.isEmpty()) {
            return showToken;
        }
        // Collision with an existing show (unique index idx_showToken) —
        // regenerate. Previously this branch dropped the regenerated value
        // and returned null; a collision is practically impossible with 25
        // secure-random alphanumeric chars, which is why it never bit.
        return validateShowToken(RandomUtil.generateToken(25));
    }

    public Boolean forgotPassword(String email) {
        Optional<Show> show = this.showRepository.findByEmailCollation(email);
        if(show.isPresent()) {
            String passwordResetLink = RandomUtil.generateToken(25);
            show.get().setPasswordResetLink(passwordResetLink);
            show.get().setPasswordResetExpiry(LocalDateTime.now().plusDays(1));
            this.showRepository.save(show.get());
            MailerSendResponse response = this.emailUtil.sendForgotPasswordEmail(show.get(), passwordResetLink);
            if(response.responseStatusCode != 202) {
                throw new RuntimeException(StatusResponse.EMAIL_CANNOT_BE_SENT.name());
            }
            return true;
        }
        throw new RuntimeException(StatusResponse.UNAUTHORIZED.name());
    }

    public Boolean verifyEmail(String showToken) {
        Optional<Show> show = this.showRepository.findByShowToken(showToken);
        if(show.isPresent()) {
            show.get().setEmailVerified(true);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNAUTHORIZED.name());
    }

    public Boolean resetPassword() {
        // Authorized by the scoped password-reset capability token (not a
        // @RequiresAccess session), validated here the same way verifyMfa
        // validates the MFA-pending token.
        String showToken = this.authUtil.validatePasswordResetToken(this.authUtil.getCurrentRequest());
        Optional<Show> show = this.showRepository.findByShowToken(showToken);
        if(show.isEmpty()) {
            throw new RuntimeException(StatusResponse.UNAUTHORIZED.name());
        }
        String updatedPassword = this.authUtil.getPasswordFromHeader(this.authUtil.getCurrentRequest());
        if (updatedPassword != null) {
            BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
            String hashedPassword = passwordEncoder.encode(updatedPassword);
            show.get().setPassword(hashedPassword);
            show.get().setPasswordResetLink(null);
            show.get().setPasswordResetExpiry(null);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNAUTHORIZED.name());
    }

    public Boolean updatePassword() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            var request = this.authUtil.getCurrentRequest();
            String password = this.authUtil.getPasswordFromHeader(request);
            String updatedPassword = this.authUtil.getUpdatedPasswordFromHeader(request);
            if (updatedPassword != null) {
                BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
                boolean passwordsMatch = passwordEncoder.matches(password, show.get().getPassword());
                if(passwordsMatch) {
                    String hashedPassword = passwordEncoder.encode(updatedPassword);
                    show.get().setPassword(hashedPassword);
                    this.showRepository.save(show.get());
                    return true;
                }else {
                    throw new RuntimeException(StatusResponse.UNAUTHORIZED.name());
                }
            }
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean updateUserProfile(UserProfile userProfile) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            show.get().setUserProfile(userProfile);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // PRD-013 P0-1 — marketing/lifecycle email consent. Strict model (a):
    // only marketingOptIn=true permits email to live in PostHog as a
    // person property; the timestamp records when consent last changed.
    // Targeted $set rather than load-and-save: Show documents run to
    // megabytes (stats arrays), and a full-document write here could
    // clobber a concurrent writer (autosave, heartbeat) with a stale copy.
    public Boolean updateEmailPreference(Boolean marketingOptIn) {
        boolean optedIn = Boolean.TRUE.equals(marketingOptIn);
        Query byToken = new Query(Criteria.where("showToken").is(authUtil.getTokenDTO().getShowToken()));
        long matched = this.mongoTemplate.updateFirst(byToken, new Update()
                .set("marketingOptIn", optedIn)
                .set("optInUpdatedAt", LocalDateTime.now()), Show.class).getMatchedCount();
        if (matched == 0) {
            throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
        }
        if (!optedIn) {
            // The server owns the consent record, so it also owns the scrub:
            // the browser's own $unset capture is best-effort (adblock, tab
            // close, network), and an opted-out user who never logs in again
            // would otherwise keep their email on the PostHog person forever.
            // No-op when POSTHOG_API_KEY isn't configured (self-host).
            Query subdomainOnly = new Query(Criteria.where("showToken").is(authUtil.getTokenDTO().getShowToken()));
            subdomainOnly.fields().include("showSubdomain");
            Show show = this.mongoTemplate.findOne(subdomainOnly, Show.class);
            if (show != null && StringUtils.isNotBlank(show.getShowSubdomain())) {
                this.postHogUtil.scrubEmailConsent(show.getShowSubdomain());
            }
        }
        return true;
    }

    public ApiAccess requestApiAccess() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            if(show.get().getApiAccess() == null) {
                show.get().setApiAccess(ApiAccess.builder()
                        .apiAccessActive(false)
                        .build());
            }
            if(show.get().getApiAccess().getApiAccessActive()) {
                throw new RuntimeException(StatusResponse.API_ACCESS_REQUESTED.name());
            }
            String accessToken = RandomUtil.generateToken(20);
            String secretKey = RandomUtil.generateToken(20);
            show.get().getApiAccess().setApiAccessActive(true);
            show.get().getApiAccess().setApiAccessToken(accessToken);
            show.get().getApiAccess().setApiAccessSecret(secretKey);
            this.showRepository.save(show.get());
            // Email is best-effort. Previously a non-202 from MailerSend
            // triggered a "rollback" that re-applied the same values it
            // just persisted, then threw UNEXPECTED_ERROR — so the user
            // saw a generic error toast while their show had active
            // credentials they never received via email. The actual
            // source of truth for the credentials is the GraphQL
            // response: the UI displays the secret immediately and only
            // shows it once. Log the email failure so it's visible in
            // observability, but return success so the user can copy
            // the credentials from the screen. Same pattern is expected
            // for the rotation-email flow tracked by #138 (issue #139).
            MailerSendResponse response = this.emailUtil.sendRequestApiAccessEmail(show.get(), accessToken, secretKey);
            if(response == null || response.responseStatusCode != 202) {
                log.warn("requestApiAccess: confirmation email failed for show={} status={}",
                        show.get().getShowSubdomain(),
                        response == null ? "null" : String.valueOf(response.responseStatusCode));
            }
            return show.get().getApiAccess();
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public String refreshApiSecret() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            if(show.get().getApiAccess() == null || !show.get().getApiAccess().getApiAccessActive()) {
                throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
            }
            String secretKey = RandomUtil.generateToken(20);
            show.get().getApiAccess().setApiAccessSecret(secretKey);
            this.showRepository.save(show.get());
            return secretKey;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    /**
     * Rotate the show's {@code showToken} — the FPP/xSchedule plugin
     * credential ({@code showtoken} header on every plugins-api request)
     * AND the identity claim inside the control-panel session JWT.
     *
     * <p>Two consequences drive the shape of this method:
     * <ul>
     *   <li>The caller's current JWT dies the moment the new token
     *   persists, so a re-issued JWT (signed with the new token) is
     *   minted BEFORE saving and returned for the UI to hot-swap. If
     *   signing fails, nothing is persisted — a rotation without a
     *   replacement session would strand the user.</li>
     *   <li>The user's FPP plugin(s) keep sending the old token and 404
     *   until the new value is manually pasted into the plugin config.
     *   That's unavoidable server-side; the UI warns before rotating.</li>
     * </ul>
     */
    public RotateShowTokenResponse rotateShowToken() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            String newShowToken = this.validateShowToken(RandomUtil.generateToken(25));
            show.get().setShowToken(newShowToken);
            String serviceToken = this.authUtil.signJwt(show.get());
            if(serviceToken == null) {
                throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
            }
            this.showRepository.save(show.get());
            return RotateShowTokenResponse.builder()
                    .showToken(newShowToken)
                    .serviceToken(serviceToken)
                    .build();
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean deleteAccount() {
        this.showRepository.deleteByShowToken(authUtil.getTokenDTO().getShowToken());
        return true;
    }

    public Boolean updateShow(String email, String showName) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            boolean changesMade = false;
            if(!StringUtils.equalsIgnoreCase(show.get().getEmail(), email)) {
                changesMade = true;
                show.get().setEmailVerified(false);
                show.get().setEmail(email);
                MailerSendResponse emailResponse = this.emailUtil.sendSignUpEmail(show.get());
                if(emailResponse.responseStatusCode != 202) {
                    show.get().setEmailVerified(true);
                    show.get().setEmail(show.get().getEmail());
                    throw new RuntimeException(StatusResponse.EMAIL_CANNOT_BE_SENT.name());
                }
            }
            if(!StringUtils.equalsIgnoreCase(show.get().getShowName(), showName)) {
                if (!ShowNames.isValid(showName)) {
                    throw new RuntimeException(ShowNames.INVALID_SHOW_NAME);
                }
                String showSubdomain = ShowNames.subdomainFor(showName);
                Optional<Show> showCheck = this.showRepository.findByShowSubdomain(showSubdomain);
                if(showCheck.isPresent()) {
                    throw new RuntimeException(StatusResponse.SHOW_EXISTS.name());
                }
                changesMade = true;
                show.get().setShowName(showName);
                show.get().setShowSubdomain(showSubdomain);
            }
            if(changesMade) {
                this.showRepository.save(show.get());
            }
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean updatePreferences(Preference preferences) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // #175 — drop IP-list entries the viewer's matcher can't act on.
            // The control panel validates these at entry, but an entry saved
            // before that existed (or posted directly) would otherwise sit in
            // the list looking active while matching nothing. Same grammar on
            // both sides: IpMatcher is the single definition of what's valid.
            preferences.setBlockedViewerIps(retainUsableIpRules(show.get(), "blockedViewerIps", preferences.getBlockedViewerIps()));
            preferences.setVotingExemptIps(retainUsableIpRules(show.get(), "votingExemptIps", preferences.getVotingExemptIps()));
            preferences.setStatsExcludedIps(retainUsableIpRules(show.get(), "statsExcludedIps", preferences.getStatsExcludedIps()));

            // Capability-URL token for the public Wrapped page. Generated
            // server-side on the wrappedPublic null/false -> true transition
            // if no token exists yet. Preserved on subsequent updates so
            // share links don't churn. To rotate, a future "Regenerate
            // share link" action explicitly clears wrappedShareToken before
            // re-saving with wrappedPublic=true. Clients can't set the
            // token field themselves (we overwrite from the existing or
            // newly-generated value).
            Preference current = show.get().getPreferences();
            String existingToken = current == null ? null : current.getWrappedShareToken();
            boolean wantsPublic = Boolean.TRUE.equals(preferences.getWrappedPublic());
            if (wantsPublic && (existingToken == null || existingToken.isEmpty())) {
                preferences.setWrappedShareToken(generateWrappedShareToken());
            } else {
                preferences.setWrappedShareToken(existingToken);
            }
            // #163 — lastPlayCountedAt is the plugins-api nightly-reset clock,
            // written on play and never by the operator (not in PreferenceInput).
            // Preserve it from the existing doc so a settings save doesn't null it
            // and spuriously reset every song's nightly tally mid-show.
            preferences.setLastPlayCountedAt(current == null ? null : current.getLastPlayCountedAt());
            // #162 — votingWindowStartedAt and lastVoteCountedAt are the parallel
            // server-managed vote-window clocks, written by the viewer on votes and
            // never by the operator (not in PreferenceInput). Preserve them too so a
            // settings save doesn't null them and silently reset every viewer's
            // daily-vote cap + "votes left" countdown to full mid-show.
            preferences.setVotingWindowStartedAt(current == null ? null : current.getVotingWindowStartedAt());
            preferences.setLastVoteCountedAt(current == null ? null : current.getLastVoteCountedAt());
            // sequencesPlayed is the plugins-api PSA cadence counter. The UI
            // echoes back the value it loaded with the page, so keep the live
            // value; toggling viewer control still starts the count over.
            boolean viewerControlToggled = current == null
                    || Boolean.TRUE.equals(current.getViewerControlEnabled())
                            != Boolean.TRUE.equals(preferences.getViewerControlEnabled());
            preferences.setSequencesPlayed(viewerControlToggled ? Integer.valueOf(0) : current.getSequencesPlayed());
            // Shows-map cache eviction: if this save changes what either map
            // renders (visibility tier or coordinates), drop the 5-minute
            // cache so the operator's toggle takes effect immediately.
            boolean mapProjectionChanged = current == null
                    || !Objects.equals(current.getShowOnMap(), preferences.getShowOnMap())
                    || !Objects.equals(current.getShowOnMapPublic(), preferences.getShowOnMapPublic())
                    || !Objects.equals(current.getShowLatitude(), preferences.getShowLatitude())
                    || !Objects.equals(current.getShowLongitude(), preferences.getShowLongitude());
            show.get().setPreferences(preferences);
            this.showRepository.save(show.get());
            if (mapProjectionChanged) {
                this.graphQLQueryService.evictShowsOnAMapCache();
            }
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // 32-char URL-safe random token from a CSPRNG. ~192 bits of entropy,
    // not guessable in any feasible time. Kept separate from showToken
    // (which is the operator-side bearer credential).
    private static String generateWrappedShareToken() {
        byte[] bytes = new byte[24];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public List<ViewerPage> updatePages(List<ViewerPage> pages) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // #191: enforce the per-show page cap. Reject only growth: a list
            // longer than the cap is allowed when it is no longer than what's
            // already stored, so shows that predate enforcement can still
            // edit, rename and reorder. Checked before anything is touched so
            // a rejected save writes nothing.
            int storedCount = show.get().getPages() == null ? 0 : show.get().getPages().size();
            int incomingCount = pages == null ? 0 : pages.size();
            if (incomingCount > ViewerPageService.MAX_PAGES_PER_SHOW && incomingCount > storedCount) {
                throw new RuntimeException(StatusResponse.PAGE_LIMIT_REACHED.name());
            }
            // Preserve pageIds across the wholesale-replace by matching
            // incoming pages to existing ones — first by pageId (the
            // post-PR-A stable identifier), falling back to name for legacy
            // clients that haven't started sending pageId yet (Monaco may
            // continue not to send it indefinitely). Net-new pages without
            // a match get a fresh UUID minted in prepareForWrite.
            //
            // The wholesale-replace itself stays — Monaco is the only
            // writer today and it sends the full set. Per-page atomic
            // writes (Decision 5: positional arrayFilters) become
            // necessary in PR-B when external clients (RFPB) join the
            // writers list.
            List<ViewerPage> existingPages = show.get().getPages();
            Map<String, ViewerPage> existingByName = existingPages == null
                    ? Map.of()
                    : existingPages.stream()
                            .filter(p -> p != null && p.getName() != null)
                            .collect(Collectors.toMap(
                                    ViewerPage::getName,
                                    p -> p,
                                    (a, b) -> a));
            Map<UUID, ViewerPage> existingById = existingPages == null
                    ? Map.of()
                    : existingPages.stream()
                            .filter(p -> p != null && p.getPageId() != null)
                            .collect(Collectors.toMap(
                                    ViewerPage::getPageId,
                                    p -> p,
                                    (a, b) -> a));
            for (ViewerPage incoming : pages) {
                if (incoming == null) continue;
                if (incoming.getPageId() == null) {
                    ViewerPage match = incoming.getName() == null
                            ? null
                            : existingByName.get(incoming.getName());
                    if (match != null && match.getPageId() != null) {
                        incoming.setPageId(match.getPageId());
                    }
                } else {
                    // Caller-supplied pageId — verify it belongs to this show
                    // to prevent cross-show ID injection. Reset to null so
                    // prepareForWrite mints a fresh one if not.
                    if (!existingById.containsKey(incoming.getPageId())) {
                        incoming.setPageId(null);
                    }
                }
                this.viewerPageService.prepareForWrite(incoming);
            }
            show.get().setPages(pages);
            this.showRepository.save(show.get());
            // Return the persisted list (with server-minted pageIds + updatedAt
            // populated in prepareForWrite above) so the client doesn't have to
            // refetch getShow to learn the id of a newly-created page.
            return pages;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean updatePsaSequences(List<PsaSequence> psaSequences) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // lastPlayed is server-owned (#225): keep the stored value for a
            // PSA already in the list and stamp a new one with server time.
            // The client's value is either stale or browser-local time with
            // no zone, which lands hours in the future for shows east of UTC
            // and pins the plugin's round-robin (min lastPlayed) on one PSA.
            Map<String, LocalDateTime> storedLastPlayed = new HashMap<>();
            if (show.get().getPsaSequences() != null) {
                for (PsaSequence stored : show.get().getPsaSequences()) {
                    if (stored != null && stored.getName() != null) {
                        storedLastPlayed.put(stored.getName(), stored.getLastPlayed());
                    }
                }
            }
            LocalDateTime now = LocalDateTime.now();
            if (psaSequences != null) {
                for (PsaSequence incoming : psaSequences) {
                    if (incoming == null) continue;
                    incoming.setLastPlayed(storedLastPlayed.containsKey(incoming.getName())
                            ? storedLastPlayed.get(incoming.getName())
                            : now);
                }
            }
            show.get().setPsaSequences(psaSequences);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // PSA-v2 PR-5 (Q1) — soft-enable/disable a PSA by name without
    // touching its position in the list or the lastPlayed timestamp.
    // Throws UNEXPECTED_ERROR if the show is missing; throws
    // INVALID_PSA_NAME if the named PSA isn't present in
    // psaSequences[] (UI is expected to keep the list in sync, so
    // mismatch here means stale state worth surfacing as an error
    // rather than silently no-op'ing).
    public Boolean updatePsaEnabled(String name, Boolean enabled) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isEmpty()) {
            throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
        }
        List<PsaSequence> list = show.get().getPsaSequences();
        if(list == null) {
            throw new RuntimeException(StatusResponse.INVALID_PSA_NAME.name());
        }
        PsaSequence match = list.stream()
                .filter(p -> p != null && StringUtils.equals(p.getName(), name))
                .findFirst()
                .orElse(null);
        if(match == null) {
            throw new RuntimeException(StatusResponse.INVALID_PSA_NAME.name());
        }
        match.setEnabled(enabled);
        this.showRepository.save(show.get());
        return true;
    }

    // PSA-v2 PR-5 (Q7) — operator pick of the next PSA. Single-shot
    // override: PR-2 will read + clear it at the next sequence
    // boundary. Pass null/empty to clear a pending override. A
    // non-null/non-empty name MUST match a PSA in
    // Show.psaSequences[]; otherwise reject so the operator sees a
    // clear error rather than silently saving a name that will never
    // fire.
    // Marker on Request.viewerRequested for entries injected via Q7
    // operator override. Lets setNextPsaOverride(null) find and undo the
    // injection (cancel pending). Mirrors PR-3's "LEADER" marker pattern.
    private static final String OVERRIDE_REQUEST_MARKER = PendingPsaOverride.REQUEST_MARKER;

    public Boolean setNextPsaOverride(String name) {
        String showToken = authUtil.getTokenDTO().getShowToken();
        Show s = this.showRepository.findByShowToken(showToken)
                .orElseThrow(() -> new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name()));
        Query query = Query.query(Criteria.where("showToken").is(showToken));

        // PSA-v2 review item 3: write with targeted atomic $pull/$push/$set
        // instead of showRepository.save() (a full-document replace). During a
        // live show, viewers ($push request/vote) and the FPP plugin
        // (updateWhatsPlaying) write this same document concurrently, so a
        // read-modify-save here silently clobbered their writes (lost updates).

        // Cancel pending: drop OVERRIDE-marked requests AND the override vote
        // (item 8 — voting-mode overrides leave a vote, not a request) and
        // clear the safety-net field. The X on Special Roles / the dashboard
        // pseudo-row both call this with null.
        if(StringUtils.isBlank(name)) {
            this.mongoTemplate.updateFirst(query, new Update()
                    .pull("requests", new Document("viewerRequested", OVERRIDE_REQUEST_MARKER))
                    .pull("votes", new Document("ownerOverride", true))
                    .set("nextPsaOverride", null), Show.class);
            return true;
        }

        // Validate the PSA exists in the configured list.
        List<PsaSequence> psas = s.getPsaSequences();
        Optional<PsaSequence> psaMatch = (psas == null) ? Optional.empty() : psas.stream()
                .filter(p -> p != null && StringUtils.equals(p.getName(), name))
                .findFirst();
        if(psaMatch.isEmpty()) {
            throw new RuntimeException(StatusResponse.INVALID_PSA_NAME.name());
        }

        // PSA-v2 Q7 (revised 2026-06-01): inject the PSA into the queue at
        // mutation time, not on the next FPP updateWhatsPlaying. The original
        // "set field, consume on next sequence change" design introduced a
        // full-song delay — FPP polls nextPlaylistInQueue ~3 seconds before
        // sequence end, and by that point the override hadn't been consumed
        // yet. With immediate injection, the very next FPP poll picks it up.
        //
        // The plugin-side handlePsaOverride still exists as a safety net for
        // any pathway that writes Show.nextPsaOverride directly.
        Optional<Sequence> sequenceMatch = (s.getSequences() == null) ? Optional.empty() : s.getSequences().stream()
                .filter(seq -> seq != null && StringUtils.equalsIgnoreCase(seq.getName(), name))
                .findFirst();
        if(sequenceMatch.isEmpty()) {
            // PSA name is in the list but the FPP-synced sequence isn't —
            // fall back to the field-set / handlePsaOverride safety-net so a
            // warning surfaces on the next FPP tick.
            this.mongoTemplate.updateFirst(query, new Update().set("nextPsaOverride", name), Show.class);
            return true;
        }
        Sequence seq = sequenceMatch.get();

        // Step 1 (atomic): single-shot dedup — pull any prior override request
        // + vote so click-click-click doesn't pile up — stamp the PSA's
        // lastPlayed, and clear the safety-net field. $pull and $push can't
        // touch the same array path in one update, so the push is Step 2.
        this.mongoTemplate.updateFirst(query, new Update()
                .pull("requests", new Document("viewerRequested", OVERRIDE_REQUEST_MARKER))
                .pull("votes", new Document("ownerOverride", true))
                .set("psaSequences.$[psa].lastPlayed", LocalDateTime.now())
                .filterArray(Criteria.where("psa.name").is(name))
                .set("nextPsaOverride", null), Show.class);

        // Step 2 (atomic): inject the override. The vote is marked
        // ownerOverride=true so the cancel / dedup paths above can find and
        // remove it — votes carry no position, and in voting mode there's no
        // request to mark, so without this an override vote could never be
        // cancelled and repeated clicks piled up (review item 8).
        Update inject = new Update().push("votes", Vote.builder()
                .sequence(seq)
                .ownerVoted(false)
                .ownerOverride(true)
                .systemInjected(true)
                .lastVoteTime(LocalDateTime.now())
                .votes(2000)
                .build());

        ViewerControlMode mode = s.getPreferences() != null ? s.getPreferences().getViewerControlMode() : null;
        if(mode != ViewerControlMode.VOTING) {
            // JUKEBOX (default): priority position so this plays first.
            // Position = min(existing non-override positions) - 1, or 1 if the
            // queue is empty (computed from the read snapshot).
            int position = 1;
            if(s.getRequests() != null) {
                Optional<Integer> minPosition = s.getRequests().stream()
                        .filter(r -> r != null
                                && !StringUtils.equals(r.getViewerRequested(), OVERRIDE_REQUEST_MARKER))
                        .map(Request::getPosition)
                        .filter(Objects::nonNull)
                        .min(Integer::compareTo);
                if(minPosition.isPresent()) {
                    position = minPosition.get() - 1;
                }
            }
            inject.push("requests", Request.builder()
                    .sequence(seq)
                    .ownerRequested(false)
                    .viewerRequested(OVERRIDE_REQUEST_MARKER)
                    .position(position)
                    .build());
        }
        this.mongoTemplate.updateFirst(query, inject, Show.class);
        return true;
    }

    // #167 — force-to-top vote value, above the group-winner (2099), leader
    // (2001), and PSA (2000) sentinels so a forced song always wins the next
    // selection. >= SYSTEM_VOTE_FLOOR, so it's systemInjected and stays out of
    // viewer-facing tallies.
    private static final int FORCE_TO_TOP_VOTES = 2100;

    /**
     * #167 — force an operator-chosen song to play next, stat-neutral. Mirrors
     * the PSA "Play Next" override ({@link #setNextPsaOverride}) but for any
     * active sequence: injects a top-priority {@code ownerOverride} vote (voting)
     * plus a front-of-queue request (jukebox), reusing the OVERRIDE marker so the
     * cancel/dedup paths find it. The override bypasses the #109/#163/#73 rules
     * (it's systemInjected) and records no vote win — plugins-api skips the
     * {@code votingWin} stat and the leader for {@code ownerOverride} winners,
     * and jukebox plays of operator-injected requests record no jukebox stat.
     * A blank {@code name} cancels a pending override.
     */
    public Boolean forceNextSong(String name) {
        String showToken = authUtil.getTokenDTO().getShowToken();
        Show s = this.showRepository.findByShowToken(showToken)
                .orElseThrow(() -> new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name()));
        Query query = Query.query(Criteria.where("showToken").is(showToken));

        // Cancel pending: drop the OVERRIDE request + override vote. There's one
        // "next override" slot, shared with the PSA override.
        if (StringUtils.isBlank(name)) {
            this.mongoTemplate.updateFirst(query, new Update()
                    .pull("requests", new Document("viewerRequested", OVERRIDE_REQUEST_MARKER))
                    .pull("votes", new Document("ownerOverride", true)), Show.class);
            return true;
        }

        // Validate: must be an active sequence on the FPP-synced list.
        Optional<Sequence> sequenceMatch = (s.getSequences() == null) ? Optional.empty() : s.getSequences().stream()
                .filter(seq -> seq != null && StringUtils.equalsIgnoreCase(seq.getName(), name)
                        && Boolean.TRUE.equals(seq.getActive()))
                .findFirst();
        if (sequenceMatch.isEmpty()) {
            throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
        }
        Sequence seq = sequenceMatch.get();

        // Single-shot dedup: pull any prior override request + vote so repeated
        // clicks don't pile up ($pull and $push can't touch the same path in one
        // update, so the push is a second step).
        this.mongoTemplate.updateFirst(query, new Update()
                .pull("requests", new Document("viewerRequested", OVERRIDE_REQUEST_MARKER))
                .pull("votes", new Document("ownerOverride", true)), Show.class);

        // Inject the override. ownerOverride=true so the cancel/dedup paths find it.
        Update inject = new Update().push("votes", Vote.builder()
                .sequence(seq)
                .ownerVoted(false)
                .ownerOverride(true)
                .systemInjected(true)
                .lastVoteTime(LocalDateTime.now())
                .votes(FORCE_TO_TOP_VOTES)
                .build());

        ViewerControlMode mode = s.getPreferences() != null ? s.getPreferences().getViewerControlMode() : null;
        if (mode != ViewerControlMode.VOTING) {
            // JUKEBOX (default): front of queue (min existing non-override position - 1).
            int position = 1;
            if (s.getRequests() != null) {
                Optional<Integer> minPosition = s.getRequests().stream()
                        .filter(r -> r != null
                                && !StringUtils.equals(r.getViewerRequested(), OVERRIDE_REQUEST_MARKER))
                        .map(Request::getPosition)
                        .filter(Objects::nonNull)
                        .min(Integer::compareTo);
                if (minPosition.isPresent()) {
                    position = minPosition.get() - 1;
                }
            }
            inject.push("requests", Request.builder()
                    .sequence(seq)
                    .ownerRequested(false)
                    .viewerRequested(OVERRIDE_REQUEST_MARKER)
                    .position(position)
                    .build());
        }
        this.mongoTemplate.updateFirst(query, inject, Show.class);
        return true;
    }

    // PSA-v2 PR-5 (Q6) — leader sequence played right before each
    // viewer-requested song. Null/empty clears the field. We don't
    // validate that the name matches an FPP sequence today — the
    // existing updatePsaSequences mutation also accepts arbitrary
    // names, and PR-2's "skip-on-missing" predicate handles drift at
    // selection time. Keep the validation surface consistent.
    public Boolean setRequestLeaderSequence(String name) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isEmpty()) {
            throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
        }
        show.get().setRequestLeaderSequence(StringUtils.isBlank(name) ? null : name);
        this.showRepository.save(show.get());
        return true;
    }

    // PSA-v2 PR-5 (Q6) — leader sequence played right before each
    // voting winner. Same shape as setRequestLeaderSequence.
    public Boolean setVoteLeaderSequence(String name) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isEmpty()) {
            throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
        }
        show.get().setVoteLeaderSequence(StringUtils.isBlank(name) ? null : name);
        this.showRepository.save(show.get());
        return true;
    }

    public Boolean updateSequences(List<Sequence> sequences) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // #163 — playsToday is the plugins-api per-song nightly counter,
            // written on play and never by the operator (not in the sequence
            // input). The full-array replace below would null it for every song,
            // so preserve each incoming sequence's value from the existing doc by
            // matching on name (case-insensitive, consistent with the rest of the
            // codebase). Net-new sequences with no prior match keep their value.
            List<Sequence> existingSequences = show.get().getSequences();
            Map<String, Integer> playsTodayByName = existingSequences == null
                    ? Map.of()
                    : existingSequences.stream()
                            .filter(seq -> seq != null && seq.getName() != null && seq.getPlaysToday() != null)
                            .collect(Collectors.toMap(
                                    seq -> seq.getName().toLowerCase(Locale.ROOT),
                                    Sequence::getPlaysToday,
                                    (a, b) -> a));
            for (Sequence incoming : sequences) {
                if (incoming == null || incoming.getName() == null) continue;
                Integer existingPlaysToday = playsTodayByName.get(incoming.getName().toLowerCase(Locale.ROOT));
                if (existingPlaysToday != null) {
                    incoming.setPlaysToday(existingPlaysToday);
                }
            }
            Set<Sequence> sequencesSet = new HashSet<>(sequences);
            show.get().setSequences(sequencesSet.stream().toList());
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    private <T> List<String> namesOf(List<T> items, Function<T, String> getName) {
        if (items == null) {
            return List.of();
        }
        return items.stream().filter(Objects::nonNull).map(getName).filter(Objects::nonNull).toList();
    }

    // #128 — cascade-clear on delete. When a category/group is removed (present
    // in the existing list but absent from the incoming one), blank the matching
    // reference on its member sequences so the delete doesn't leave orphans.
    // Orphaned sequence.group memberships otherwise VANISH from the viewer
    // (replaceSequencesWithSequenceGroups drops a grouped sequence whose group
    // has no entity); orphaned categories lose their managed limit. Free-text
    // labels never promoted to an entity (not in the existing list) are
    // preserved. Renames stay client-side — the membership update follows this
    // save, so a renamed entry briefly clears here and is re-set to the new name.
    private void clearRemovedMemberships(Show show, Collection<String> existingNames,
            Collection<String> incomingNames, Function<Sequence, String> getRef,
            BiConsumer<Sequence, String> setRef) {
        Set<String> incoming = incomingNames.stream().filter(Objects::nonNull)
                .map(name -> name.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        Set<String> removed = existingNames.stream().filter(Objects::nonNull)
                .map(name -> name.toLowerCase(Locale.ROOT))
                .filter(name -> !incoming.contains(name)).collect(Collectors.toSet());
        if (removed.isEmpty() || show.getSequences() == null) {
            return;
        }
        show.getSequences().stream().filter(Objects::nonNull).forEach(seq -> {
            String ref = getRef.apply(seq);
            if (ref != null && removed.contains(ref.toLowerCase(Locale.ROOT))) {
                setRef.accept(seq, null);
            }
        });
    }

    public Boolean updateSequenceGroups(List<SequenceGroup> sequenceGroups) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // #128 — cascade-clear sequence.group for any group removed in this update.
            this.clearRemovedMemberships(show.get(),
                    this.namesOf(show.get().getSequenceGroups(), SequenceGroup::getName),
                    this.namesOf(sequenceGroups, SequenceGroup::getName),
                    Sequence::getGroup, Sequence::setGroup);
            show.get().setSequenceGroups(sequenceGroups);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // PRD-009 #128, ADR-3 — full-array replace, mirroring updateSequenceGroups,
    // with a server-side cascade-clear of Sequence.category on category delete.
    public Boolean updateCategories(List<Category> categories) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            // #128 — cascade-clear sequence.category for any category removed here.
            this.clearRemovedMemberships(show.get(),
                    this.namesOf(show.get().getCategories(), Category::getName),
                    this.namesOf(categories, Category::getName),
                    Sequence::getCategory, Sequence::setCategory);
            // #177 — a negative nightly limit reads as "<= 0" everywhere
            // downstream, which means NEVER CAPPED: the exact opposite of what
            // an operator typing "-7" intends, while the control panel would
            // still render it as "-7 per night". The UI rejects it on blur, but
            // this mutation is reachable directly, so normalise here as well.
            this.normaliseCategoryLimits(categories);
            show.get().setCategories(categories);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    /**
     * Coerce any unusable per-category nightly limit to null ("inherit the show
     * limit"). Only a negative is unusable: 0 legitimately means "never capped"
     * and a positive is the category's own limit.
     */
    private void normaliseCategoryLimits(List<Category> categories) {
        if (categories == null) {
            return;
        }
        categories.stream()
                .filter(Objects::nonNull)
                .filter(category -> category.getNightlyPlayLimit() != null && category.getNightlyPlayLimit() < 0)
                .forEach(category -> category.setNightlyPlayLimit(null));
    }

    public Boolean playSequenceFromControlPanel(Sequence sequence) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            if(show.get().getPreferences().getViewerControlMode() == ViewerControlMode.JUKEBOX) {
                boolean hasOwnerRequest = show.get().getRequests().stream()
                        .anyMatch(Request::getOwnerRequested);
                if(hasOwnerRequest) {
                    throw new RuntimeException(StatusResponse.OWNER_REQUESTED.name());
                }
                show.get().getRequests().add(Request.builder()
                        .sequence(sequence)
                        .ownerRequested(true)
                        .position(0)
                        .build());
            }else {
                boolean hasOwnerVoted = show.get().getVotes().stream()
                        .anyMatch(Vote::getOwnerVoted);
                if(hasOwnerVoted) {
                    throw new RuntimeException(StatusResponse.OWNER_REQUESTED.name());
                }
                show.get().getVotes().add(Vote.builder()
                        .sequence(sequence)
                        .ownerVoted(true)
                        .lastVoteTime(LocalDateTime.now())
                        .votes(1000)
                        .build());
            }
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean deleteSingleRequest(Integer position) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            List<Request> updatedRequests = show.get().getRequests().stream()
                    .filter(request -> !Objects.equals(request.getPosition(), position))
                    .toList();
            int requestPosition = 1;
            for(Request request : updatedRequests) {
                request.setPosition(requestPosition);
                requestPosition++;
            }
            if(CollectionUtils.isEmpty(updatedRequests)) {
                show.get().setPlayingNext("");
            }else {
                show.get().setPlayingNext(updatedRequests.get(0).getSequence().getDisplayName());
            }
            show.get().setRequests(updatedRequests);
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean deleteNowPlaying() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            show.get().setPlayingNow("");
            show.get().setPlayingNext("");
            show.get().setPlayingNextFromSchedule("");
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean purgeStats() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            this.purgeStatsForShow(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public void purgeStatsForShow(Show show) {
        if(show.getStats() == null) {
            return;
        }
        LocalDateTime purgeStatsDate = LocalDateTime.now().minusMonths(18);
        boolean changed = false;
        if(show.getStats().getPage() != null) {
            changed |= show.getStats().getPage().removeIf(stat -> stat.getDateTime().isBefore(purgeStatsDate));
        }
        if(show.getStats().getJukebox() != null) {
            changed |= show.getStats().getJukebox().removeIf(stat -> stat.getDateTime().isBefore(purgeStatsDate));
        }
        if(show.getStats().getVoting() != null) {
            changed |= show.getStats().getVoting().removeIf(stat -> stat.getDateTime().isBefore(purgeStatsDate));
        }
        if(show.getStats().getVotingWin() != null) {
            changed |= show.getStats().getVotingWin().removeIf(stat -> stat.getDateTime().isBefore(purgeStatsDate));
        }
        if(changed) {
            this.showRepository.save(show);
        }
    }

    public Boolean deleteStatsWithinRange(Long startDate, Long endDate, String timezone) {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isEmpty()) {
            throw new RuntimeException(StatusResponse.SHOW_NOT_FOUND.name());
        }

        ZonedDateTime startDateAtZone = ZonedDateTime.ofInstant(Instant.ofEpochMilli(startDate), ZoneId.of(timezone));
        ZonedDateTime endDateAtZone = ZonedDateTime.ofInstant(Instant.ofEpochMilli(endDate), ZoneId.of(timezone));

        show.get().getStats().getPage().removeIf(stat -> stat.getDateTime().isAfter(startDateAtZone.toLocalDateTime()) && stat.getDateTime().isBefore(endDateAtZone.toLocalDateTime()));
        show.get().getStats().getJukebox().removeIf(stat -> stat.getDateTime().isAfter(startDateAtZone.toLocalDateTime()) && stat.getDateTime().isBefore(endDateAtZone.toLocalDateTime()));
        show.get().getStats().getVoting().removeIf(stat -> stat.getDateTime().isAfter(startDateAtZone.toLocalDateTime()) && stat.getDateTime().isBefore(endDateAtZone.toLocalDateTime()));
        show.get().getStats().getVotingWin().removeIf(stat -> stat.getDateTime().isAfter(startDateAtZone.toLocalDateTime()) && stat.getDateTime().isBefore(endDateAtZone.toLocalDateTime()));

        this.showRepository.save(show.get());
        return true;
    }

    public Boolean resetAllVotes() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            show.get().setVotes(new ArrayList<>());
            // With the votes gone, so is this round's record of whose vote won.
            show.get().setPickedVoters(null);
            Set<Sequence> sequenceSet = show.get().getSequences().stream()
                    .peek(sequence -> sequence.setVisibilityCount(0)).collect(Collectors.toSet());
            show.get().setSequences(sequenceSet.stream().toList());
            show.get().setSequenceGroups(show.get().getSequenceGroups().stream()
                    .peek(sequenceGroup -> sequenceGroup.setVisibilityCount(0)).toList());
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    /**
     * Admin Account-Details edit — a targeted update of exactly the fields
     * ShowInput can carry, never a document replace.
     *
     * <p>The previous implementation rebuilt the Show from the GraphQL input,
     * carried over only {@code id}/{@code password}/{@code mfa}, and called
     * {@code save()}. Everything on Show but absent from ShowInput was
     * silently erased on every admin edit: {@code stats} (the season's
     * analytics), {@code viewerSessions}, {@code showNotifications},
     * {@code heartbeatGaps}, {@code versionChanges}, {@code lastFppHeartbeat},
     * and — with compliance weight, since it cannot be reconstructed — the
     * PRD-013 consent pair {@code marketingOptIn}/{@code optInUpdatedAt}.
     * The admin saw "Show Updated" and nothing else.
     *
     * <p>Semantics now: a non-null input field is written, a null one leaves
     * the stored value untouched. The trade-off is that an admin cannot null
     * a field out through the JSON editor — acceptable, because the editor is
     * seeded from a query that omits most of these fields, so "absent from
     * the payload" overwhelmingly means "not being edited", not "clear this".
     * Server-owned state (password, mfa, serviceToken, consent, telemetry) is
     * simply not in the settable list, which replaces the carry-over dance —
     * there is nothing to carry when nothing is replaced.
     */
    public Boolean adminUpdateShow(Show show) {
        if (show == null || StringUtils.isBlank(show.getShowToken())) {
            return true; // legacy contract: unknown target is a quiet no-op
        }
        Update update = new Update();
        setIfProvided(update, "email", show.getEmail());
        setIfProvided(update, "showName", show.getShowName());
        setIfProvided(update, "showSubdomain", show.getShowSubdomain());
        setIfProvided(update, "emailVerified", show.getEmailVerified());
        setIfProvided(update, "createdDate", show.getCreatedDate());
        setIfProvided(update, "lastLoginDate", show.getLastLoginDate());
        setIfProvided(update, "expireDate", show.getExpireDate());
        setIfProvided(update, "pluginVersion", show.getPluginVersion());
        setIfProvided(update, "fppVersion", show.getFppVersion());
        setIfProvided(update, "lastLoginIp", show.getLastLoginIp());
        setIfProvided(update, "showRole", show.getShowRole());
        setIfProvided(update, "apiAccess", show.getApiAccess());
        setIfProvided(update, "userProfile", show.getUserProfile());
        setIfProvided(update, "preferences", show.getPreferences());
        setIfProvided(update, "sequences", show.getSequences());
        setIfProvided(update, "sequenceGroups", show.getSequenceGroups());
        setIfProvided(update, "categories", show.getCategories());
        setIfProvided(update, "psaSequences", show.getPsaSequences());
        setIfProvided(update, "pages", show.getPages());
        setIfProvided(update, "requests", show.getRequests());
        setIfProvided(update, "votes", show.getVotes());
        setIfProvided(update, "activeViewers", show.getActiveViewers());
        setIfProvided(update, "playingNow", show.getPlayingNow());
        setIfProvided(update, "playingNext", show.getPlayingNext());
        if (update.getUpdateObject().isEmpty()) {
            return true; // token-only payload: nothing to write
        }
        this.mongoTemplate.updateFirst(
                new Query(Criteria.where("showToken").is(show.getShowToken())),
                update, Show.class);
        return true;
    }

    private static void setIfProvided(Update update, String field, Object value) {
        if (value != null) {
            update.set(field, value);
        }
    }

    public Boolean deleteAllRequests() {
        Optional<Show> show = this.showRepository.findByShowToken(authUtil.getTokenDTO().getShowToken());
        if(show.isPresent()) {
            show.get().setRequests(new ArrayList<>());
            // The viewer's addSequenceToQueue rejects a sequence matching the
            // persisted playingNext, so a stale value here would keep that
            // sequence unrequestable after the queue is emptied.
            show.get().setPlayingNext("");
            Set<Sequence> sequenceSet = show.get().getSequences().stream()
                    .peek(sequence -> sequence.setVisibilityCount(0)).collect(Collectors.toSet());
            show.get().setSequences(sequenceSet.stream().toList());
            show.get().setSequenceGroups(show.get().getSequenceGroups().stream()
                    .peek(sequenceGroup -> sequenceGroup.setVisibilityCount(0)).toList());
            this.showRepository.save(show.get());
            return true;
        }
        throw new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name());
    }

    public Boolean createNotification(Notification notification) {
        notification.setUuid(UUID.randomUUID().toString());
        notification.setCreatedDate(LocalDateTime.now());
        notification.setType(NotificationType.ADMIN);
        this.notificationRepository.save(notification);
        return true;
    }

    public Boolean createNotificationForUser(Notification notification, String subdomain) {
        Optional<Show> show = this.showRepository.findByShowSubdomain(subdomain);
        if(show.isEmpty()) {
            return false;
        }
        buildShowNotification(notification, show.get(), NotificationType.USER);
        this.showRepository.save(show.get());
        return true;
    }

    public void buildShowNotification(Notification notification, Show show, NotificationType notificationType) {
        notification.setUuid(UUID.randomUUID().toString());
        notification.setCreatedDate(LocalDateTime.now());
        notification.setType(notificationType);
        ShowNotification showNotification = toShowNotification(notification);
        if(show.getShowNotifications() == null) {
            show.setShowNotifications(new ArrayList<>());
        }
        show.getShowNotifications().add(showNotification);
    }

    /**
     * Single mapping site from a Notification to the embedded bell entry.
     * Every producer of showNotifications entries (this class and
     * ScheduledTaskService's FPP_HEALTH path) must go through here so field
     * additions (e.g. link) reach all notification types at once. Callers set
     * uuid/createdDate/type on the Notification before calling.
     */
    public static ShowNotification toShowNotification(Notification notification) {
        return ShowNotification.builder()
                .notification(NotificationModel.builder()
                          .type(notification.getType())
                          .uuid(notification.getUuid())
                          .createdDate(notification.getCreatedDate())
                          .message(notification.getMessage())
                          .preview(notification.getPreview())
                          .subject(notification.getSubject())
                          .link(notification.getLink())
                          .build())
                .read(false)
                .deleted(false)
                .build();
    }

    public Boolean deleteNotification(String uuid) {
        this.notificationRepository.deleteByUuid(uuid);
        return true;
    }

    // PRD-004: edit an existing ADMIN broadcast. Only the user-facing
    // fields (subject/preview/message/link) can change. uuid + type +
    // createdDate are immutable so per-show dismissal state (keyed off
    // uuid) keeps working across edits.
    public Boolean updateNotification(String uuid, Notification notification) {
        Notification existing = this.notificationRepository.findByUuid(uuid)
                .orElseThrow(() -> new RuntimeException(StatusResponse.UNEXPECTED_ERROR.name()));
        existing.setSubject(notification.getSubject());
        existing.setPreview(notification.getPreview());
        existing.setMessage(notification.getMessage());
        existing.setLink(notification.getLink());
        this.notificationRepository.save(existing);
        return true;
    }

}

