package com.remotefalcon.controlpanel.service;

import com.mailersend.sdk.MailerSendResponse;
import com.mongodb.client.result.UpdateResult;
import com.remotefalcon.controlpanel.dto.TokenDTO;
import com.remotefalcon.controlpanel.repository.NotificationRepository;
import com.remotefalcon.controlpanel.repository.ShowRepository;
import com.remotefalcon.controlpanel.util.ShowNames;
import com.remotefalcon.controlpanel.util.AuthUtil;
import com.remotefalcon.controlpanel.util.ClientUtil;
import com.remotefalcon.controlpanel.util.EmailUtil;
import com.remotefalcon.controlpanel.util.PostHogUtil;
import com.remotefalcon.library.documents.Notification;
import com.remotefalcon.library.documents.Show;
import com.remotefalcon.library.enums.NotificationType;
import com.remotefalcon.library.enums.StatusResponse;
import com.remotefalcon.library.enums.ViewerControlMode;
import com.remotefalcon.library.models.Category;
import com.remotefalcon.library.models.Preference;
import com.remotefalcon.library.models.PsaSequence;
import com.remotefalcon.library.models.Request;
import com.remotefalcon.library.models.Sequence;
import com.remotefalcon.library.models.SequenceGroup;
import com.remotefalcon.library.models.ShowNotification;
import com.remotefalcon.library.models.Stat;
import com.remotefalcon.library.models.UserProfile;
import com.remotefalcon.library.models.ViewerPage;
import com.remotefalcon.library.models.Vote;
import jakarta.servlet.http.HttpServletRequest;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link GraphQLMutationService} mutations beyond what
 * {@link RequestApiAccessTest}, {@link RefreshApiSecretTest}, and
 * {@link PurgeStatsForShowTest} already pin down.
 *
 * <p>Each test mocks repository + email + auth so the focus is on the
 * mutation's business logic: success path, not-found path, validation,
 * and any rollback / save semantics worth keeping honest.
 */
@ExtendWith(MockitoExtension.class)
class GraphQLMutationServiceTest {

    private static final String SHOW_TOKEN = "tok-test";

    @Mock private EmailUtil emailUtil;
    @Mock private AuthUtil authUtil;
    @Mock private ShowRepository showRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private ClientUtil clientUtil;
    @Mock private ViewerPageService viewerPageService;
    @Mock private MongoTemplate mongoTemplate;
    @Mock private PostHogUtil postHogUtil;
    @Mock private GraphQLQueryService graphQLQueryService;

    @InjectMocks private GraphQLMutationService service;

    // setNextPsaOverride now writes via atomic MongoTemplate updates rather
    // than showRepository.save() (PSA-v2 review item 3), so its tests inspect
    // the captured Update document instead of an in-memory Show. Helper:
    // returns the sub-document for a given update operator ($set/$pull/$push),
    // or an empty Document if the operator isn't present.
    private static Document op(Update update, String operator) {
        Object sub = update.getUpdateObject().get(operator);
        return sub == null ? new Document() : (Document) sub;
    }

    private void stubAuth() {
        when(authUtil.getTokenDTO()).thenReturn(TokenDTO.builder().showToken(SHOW_TOKEN).build());
    }

    private static MailerSendResponse mailer(int status) {
        MailerSendResponse r = new MailerSendResponse();
        r.responseStatusCode = status;
        return r;
    }

    // ---- signUp ----

    @Test
    void signUp_createsShow_andSendsVerifyEmail_whenAutoValidateDisabled() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.FALSE);

        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"new@example.com", "password"});
        when(clientUtil.getClientIp(req)).thenReturn("203.0.113.1");

        when(showRepository.findByEmailCollation("new@example.com")).thenReturn(Optional.empty());
        when(showRepository.findByShowSubdomain("my show".replaceAll("\\s", "").toLowerCase())).thenReturn(Optional.empty());
        when(showRepository.findByShowToken(anyString())).thenReturn(Optional.empty());
        when(emailUtil.sendSignUpEmail(any(Show.class))).thenReturn(mailer(202));

        Boolean ok = service.signUp("Matt", "S", "My Show", true);

        assertThat(ok).isTrue();
        ArgumentCaptor<Show> saved = ArgumentCaptor.forClass(Show.class);
        verify(showRepository).save(saved.capture());
        Show s = saved.getValue();
        assertThat(s.getEmail()).isEqualTo("new@example.com");
        assertThat(s.getShowName()).isEqualTo("My Show");
        assertThat(s.getShowSubdomain()).isEqualTo("myshow");
        // PRD-013 P0-1 — consent captured at signup.
        assertThat(s.getMarketingOptIn()).isTrue();
        assertThat(s.getOptInUpdatedAt()).isNotNull();
        // Auto-validate off — emailVerified mirrors that.
        assertThat(s.getEmailVerified()).isFalse();
        // Password is bcrypt-encoded.
        assertThat(new BCryptPasswordEncoder().matches("password", s.getPassword())).isTrue();
        // Default page list initialized.
        assertThat(s.getPages()).hasSize(1);
        verify(emailUtil, times(1)).sendSignUpEmail(any(Show.class));
    }

    @Test
    void signUp_throwsEmailCannotBeSent_whenAutoValidateOffAndMailerReturnsNon202() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.FALSE);
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"new@example.com", "pw"});
        when(clientUtil.getClientIp(req)).thenReturn("1.1.1.1");
        when(showRepository.findByEmailCollation(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowSubdomain(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowToken(anyString())).thenReturn(Optional.empty());
        when(emailUtil.sendSignUpEmail(any(Show.class))).thenReturn(mailer(500));

        assertThatThrownBy(() -> service.signUp("F", "L", "MyShow", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.EMAIL_CANNOT_BE_SENT.name());

        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void signUp_skipsEmail_whenAutoValidateEnabled() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.TRUE);
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"a@b.c", "pw"});
        when(clientUtil.getClientIp(req)).thenReturn("1.1.1.1");
        when(showRepository.findByEmailCollation(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowSubdomain(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowToken(anyString())).thenReturn(Optional.empty());

        // Null marketingOptIn (old client / self-host build that hides the
        // checkbox) must stay null: "never asked" is distinguishable from
        // an explicit decline, and no consent-decision timestamp may be
        // fabricated for a question that was never shown.
        Boolean ok = service.signUp("F", "L", "Auto", null);
        assertThat(ok).isTrue();

        verify(emailUtil, never()).sendSignUpEmail(any(Show.class));
        ArgumentCaptor<Show> saved = ArgumentCaptor.forClass(Show.class);
        verify(showRepository).save(saved.capture());
        assertThat(saved.getValue().getEmailVerified()).isTrue();
        assertThat(saved.getValue().getMarketingOptIn()).isNull();
        assertThat(saved.getValue().getOptInUpdatedAt()).isNull();
    }

    @Test
    void signUp_persistsExplicitDecline_withTimestamp() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.TRUE);
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"a@b.c", "pw"});
        when(clientUtil.getClientIp(req)).thenReturn("1.1.1.1");
        when(showRepository.findByEmailCollation(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowSubdomain(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowToken(anyString())).thenReturn(Optional.empty());

        assertThat(service.signUp("F", "L", "Declined", false)).isTrue();

        ArgumentCaptor<Show> saved = ArgumentCaptor.forClass(Show.class);
        verify(showRepository).save(saved.capture());
        // An explicit decline IS a consent decision: false + timestamp.
        assertThat(saved.getValue().getMarketingOptIn()).isFalse();
        assertThat(saved.getValue().getOptInUpdatedAt()).isNotNull();
    }

    @Test
    void signUp_throwsShowExists_whenEmailAlreadyRegistered() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.TRUE);
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"dup@example.com", "pw"});
        when(showRepository.findByEmailCollation("dup@example.com"))
                .thenReturn(Optional.of(Show.builder().build()));

        assertThatThrownBy(() -> service.signUp("F", "L", "Dup", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.SHOW_EXISTS.name());

        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void signUp_throwsShowExists_whenSubdomainAlreadyTaken() {
        ReflectionTestUtils.setField(service, "autoValidateEmail", Boolean.TRUE);
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(new String[]{"new@example.com", "pw"});
        when(showRepository.findByEmailCollation(anyString())).thenReturn(Optional.empty());
        when(showRepository.findByShowSubdomain("dupshow"))
                .thenReturn(Optional.of(Show.builder().build()));

        assertThatThrownBy(() -> service.signUp("F", "L", "Dup Show", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.SHOW_EXISTS.name());
    }

    @Test
    void signUp_throwsUnexpected_whenNoBasicCreds() {
        HttpServletRequest req = org.mockito.Mockito.mock(HttpServletRequest.class);
        when(authUtil.getCurrentRequest()).thenReturn(req);
        when(authUtil.getBasicAuthCredentials(req)).thenReturn(null);

        assertThatThrownBy(() -> service.signUp("F", "L", "X", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // ---- forgotPassword ----

    @Test
    void forgotPassword_setsTokenAndExpiry_sendsEmail_andReturnsTrue() {
        Show show = Show.builder().email("u@e.com").showName("X").showToken("t").build();
        when(showRepository.findByEmailCollation("u@e.com")).thenReturn(Optional.of(show));
        when(emailUtil.sendForgotPasswordEmail(any(Show.class), anyString())).thenReturn(mailer(202));

        assertThat(service.forgotPassword("u@e.com")).isTrue();
        assertThat(show.getPasswordResetLink()).isNotNull().hasSize(25);
        assertThat(show.getPasswordResetExpiry()).isAfter(LocalDateTime.now().plusHours(23));
        verify(showRepository).save(show);
    }

    @Test
    void forgotPassword_throwsEmailCannotBeSent_onNon202() {
        Show show = Show.builder().email("u@e.com").showName("X").build();
        when(showRepository.findByEmailCollation("u@e.com")).thenReturn(Optional.of(show));
        when(emailUtil.sendForgotPasswordEmail(any(Show.class), anyString())).thenReturn(mailer(500));

        assertThatThrownBy(() -> service.forgotPassword("u@e.com"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.EMAIL_CANNOT_BE_SENT.name());
    }

    @Test
    void forgotPassword_throwsUnauthorized_whenEmailNotFound() {
        when(showRepository.findByEmailCollation("nope@x.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.forgotPassword("nope@x.com"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNAUTHORIZED.name());
    }

    // ---- verifyEmail ----

    @Test
    void verifyEmail_setsFlagAndSaves() {
        Show show = Show.builder().showToken("tok").emailVerified(false).build();
        when(showRepository.findByShowToken("tok")).thenReturn(Optional.of(show));

        assertThat(service.verifyEmail("tok")).isTrue();
        assertThat(show.getEmailVerified()).isTrue();
        verify(showRepository).save(show);
    }

    @Test
    void verifyEmail_throwsUnauthorized_whenTokenNotFound() {
        when(showRepository.findByShowToken("bad")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.verifyEmail("bad"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNAUTHORIZED.name());
    }

    // ---- updateUserProfile ----

    @Test
    void updateUserProfile_setsProfileAndSaves() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        UserProfile profile = UserProfile.builder().firstName("Up").lastName("Dated").build();
        assertThat(service.updateUserProfile(profile)).isTrue();
        assertThat(show.getUserProfile()).isSameAs(profile);
        verify(showRepository).save(show);
    }

    @Test
    void updateUserProfile_throwsUnexpected_whenShowMissing() {
        stubAuth();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateUserProfile(UserProfile.builder().build()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
    }

    // ---- updateEmailPreference (PRD-013 P0-1) ----

    @Test
    void updateEmailPreference_optIn_targetedSetOfFlagAndTimestamp_noScrub() {
        stubAuth();
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(Show.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));

        assertThat(service.updateEmailPreference(true)).isTrue();

        // Targeted $set — never a full-document save (clobber hazard on
        // multi-MB Show docs with concurrent writers).
        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(Query.class), update.capture(), eq(Show.class));
        Document set = update.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(set.getBoolean("marketingOptIn")).isTrue();
        assertThat(set.get("optInUpdatedAt")).isNotNull();
        verify(showRepository, never()).save(any(Show.class));
        verify(postHogUtil, never()).scrubEmailConsent(anyString());
    }

    @Test
    void updateEmailPreference_optOut_setsFalse_andScrubsServerSide() {
        stubAuth();
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(Show.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        when(mongoTemplate.findOne(any(Query.class), eq(Show.class)))
                .thenReturn(Show.builder().showToken(SHOW_TOKEN).showSubdomain("myshow").build());

        assertThat(service.updateEmailPreference(false)).isTrue();

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(Query.class), update.capture(), eq(Show.class));
        assertThat(update.getValue().getUpdateObject().get("$set", Document.class).getBoolean("marketingOptIn")).isFalse();
        // Server-owned enforcement: the consent record's owner also scrubs
        // the PostHog person, so a lost browser capture can't leave PII behind.
        verify(postHogUtil).scrubEmailConsent("myshow");
    }

    @Test
    void updateEmailPreference_optOut_skipsScrub_whenSubdomainUnavailable() {
        stubAuth();
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(Show.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        when(mongoTemplate.findOne(any(Query.class), eq(Show.class))).thenReturn(null);

        assertThat(service.updateEmailPreference(false)).isTrue();
        verify(postHogUtil, never()).scrubEmailConsent(anyString());
    }

    @Test
    void updateEmailPreference_throwsUnexpected_whenShowMissing() {
        stubAuth();
        when(mongoTemplate.updateFirst(any(Query.class), any(Update.class), eq(Show.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null));
        assertThatThrownBy(() -> service.updateEmailPreference(true))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
        verify(postHogUtil, never()).scrubEmailConsent(anyString());
    }

    // ---- updateShow ----

    @Test
    void updateShow_emailUnchanged_nameUnchanged_doesNothingButReturnsTrue() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("same@x.com").showName("Same Name").showSubdomain("samename").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.updateShow("same@x.com", "Same Name")).isTrue();
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void updateShow_emailChanged_resendsVerificationAndUnsetsVerified() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("old@x.com").showName("Same").showSubdomain("same")
                .emailVerified(true).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(emailUtil.sendSignUpEmail(any(Show.class))).thenReturn(mailer(202));

        assertThat(service.updateShow("new@x.com", "Same")).isTrue();
        assertThat(show.getEmail()).isEqualTo("new@x.com");
        assertThat(show.getEmailVerified()).isFalse();
        verify(showRepository).save(show);
    }

    @Test
    void updateShow_emailChangeMailerFails_throwsEmailCannotBeSent() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("old@x.com").showName("Same").showSubdomain("same").emailVerified(true).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(emailUtil.sendSignUpEmail(any(Show.class))).thenReturn(mailer(500));

        assertThatThrownBy(() -> service.updateShow("new@x.com", "Same"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.EMAIL_CANNOT_BE_SENT.name());
    }

    @Test
    void updateShow_nameChange_updatesSubdomain_whenAvailable() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("same@x.com").showName("Old Name").showSubdomain("oldname").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(showRepository.findByShowSubdomain("brandnew")).thenReturn(Optional.empty());

        assertThat(service.updateShow("same@x.com", "Brand New")).isTrue();
        assertThat(show.getShowName()).isEqualTo("Brand New");
        assertThat(show.getShowSubdomain()).isEqualTo("brandnew");
        verify(showRepository).save(show);
    }

    @Test
    void updateShow_nameChange_throwsShowExists_whenSubdomainTaken() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("same@x.com").showName("Old").showSubdomain("old").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(showRepository.findByShowSubdomain("taken"))
                .thenReturn(Optional.of(Show.builder().build()));

        assertThatThrownBy(() -> service.updateShow("same@x.com", "Taken"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.SHOW_EXISTS.name());
    }

    // #217: the rename path used to accept any character, so "Matty's Lights"
    // became the unreachable subdomain matty'slights.
    @Test
    void updateShow_nameChange_rejectsCharactersAHostnameCannotCarry() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("same@x.com").showName("Old").showSubdomain("old").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.updateShow("same@x.com", "Matty's Lights"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(ShowNames.INVALID_SHOW_NAME);
        assertThat(show.getShowName()).isEqualTo("Old");
        assertThat(show.getShowSubdomain()).isEqualTo("old");
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void updateShow_nameChange_allowsHyphens() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("same@x.com").showName("Old").showSubdomain("old").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(showRepository.findByShowSubdomain("barrington-njlights")).thenReturn(Optional.empty());

        assertThat(service.updateShow("same@x.com", "Barrington-NJ Lights")).isTrue();
        assertThat(show.getShowSubdomain()).isEqualTo("barrington-njlights");
    }

    // A show whose name predates the rule can still change its email.
    @Test
    void updateShow_emailOnly_doesNotRevalidateALegacyName() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .email("old@x.com").showName("Cormier's Lights").showSubdomain("cormier'slights").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        when(emailUtil.sendSignUpEmail(any(Show.class))).thenReturn(mailer(202));

        assertThat(service.updateShow("new@x.com", "Cormier's Lights")).isTrue();
        assertThat(show.getEmail()).isEqualTo("new@x.com");
    }

    @Test
    void signUp_rejectsInvalidShowName_beforeTouchingTheDatabase() {
        assertThatThrownBy(() -> service.signUp("F", "L", "Matty's Lights", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(ShowNames.INVALID_SHOW_NAME);
        verify(showRepository, never()).save(any(Show.class));
        verify(showRepository, never()).findByShowSubdomain(anyString());
    }

    // ---- updatePreferences (wrappedShareToken token-management quirks) ----

    @Test
    void updatePreferences_generatesShareToken_whenFlippingPublicTrue() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder()
                        .viewerControlEnabled(false)
                        .wrappedPublic(false)
                        .build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Preference newPrefs = Preference.builder()
                .viewerControlEnabled(false)
                .wrappedPublic(true)
                .build();
        assertThat(service.updatePreferences(newPrefs)).isTrue();
        assertThat(newPrefs.getWrappedShareToken()).isNotNull().isNotEmpty();
    }

    @Test
    void updatePreferences_preservesExistingShareToken_whenStillPublic() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder()
                        .viewerControlEnabled(false)
                        .wrappedPublic(true)
                        .wrappedShareToken("EXISTING-TOKEN")
                        .build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Preference newPrefs = Preference.builder()
                .viewerControlEnabled(false)
                .wrappedPublic(true)
                .build();
        service.updatePreferences(newPrefs);
        assertThat(newPrefs.getWrappedShareToken()).isEqualTo("EXISTING-TOKEN");
    }

    @Test
    void updatePreferences_resetsSequencesPlayed_whenViewerControlEnabledFlips() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlEnabled(false).sequencesPlayed(42).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Preference newPrefs = Preference.builder()
                .viewerControlEnabled(true).sequencesPlayed(99).build();
        service.updatePreferences(newPrefs);

        // The mutation should have force-reset the counter to 0.
        assertThat(newPrefs.getSequencesPlayed()).isZero();
    }

    // ---- updatePreferences (shows-map cache eviction) ----

    @Test
    void updatePreferences_evictsMapCache_whenVisibilityOrCoordsChange() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().showOnMap(true).showOnMapPublic(false)
                        .showLatitude(35.0f).showLongitude(-80.0f).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.updatePreferences(Preference.builder().showOnMap(true).showOnMapPublic(true)
                .showLatitude(35.0f).showLongitude(-80.0f).build());

        verify(graphQLQueryService).evictShowsOnAMapCache();
    }

    @Test
    void updatePreferences_doesNotEvictMapCache_whenMapProjectionUntouched() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().showOnMap(true).showOnMapPublic(false)
                        .showLatitude(35.0f).showLongitude(-80.0f).jukeboxDepth(3).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // Unrelated preference change — same visibility flags and coords.
        service.updatePreferences(Preference.builder().showOnMap(true).showOnMapPublic(false)
                .showLatitude(35.0f).showLongitude(-80.0f).jukeboxDepth(7).build());

        verify(graphQLQueryService, never()).evictShowsOnAMapCache();
    }

    @Test
    void updatePreferences_throwsUnexpected_whenShowMissing() {
        stubAuth();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updatePreferences(Preference.builder().build()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
    }

    @Test
    void updatePreferences_preservesLastPlayCountedAt_andPersistsNightlyPlayLimit() {
        // #163 — lastPlayCountedAt is the plugins-api nightly-reset clock, not in
        // PreferenceInput, so the UI sends it null. The mutation must preserve the
        // existing value (nulling it would reset every song's nightly tally
        // mid-show), while the operator-set nightlyPlayLimit flows through.
        stubAuth();
        java.time.LocalDateTime clock = java.time.LocalDateTime.now().minusHours(2);
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().lastPlayCountedAt(clock).nightlyPlayLimit(1).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // As the UI sends it: nightlyPlayLimit set, lastPlayCountedAt absent.
        Preference newPrefs = Preference.builder().nightlyPlayLimit(3).build();
        service.updatePreferences(newPrefs);

        assertThat(newPrefs.getLastPlayCountedAt()).isEqualTo(clock);
        assertThat(show.getPreferences().getNightlyPlayLimit()).isEqualTo(3);
    }

    @Test
    void updatePreferences_preservesLiveSequencesPlayed_overStaleClientValue() {
        // sequencesPlayed is the plugins-api PSA cadence counter. The UI sends
        // back whatever value it loaded with the page, so a save must keep the
        // live value or the next PSA lands early or late.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlEnabled(true).sequencesPlayed(5).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Preference newPrefs = Preference.builder().viewerControlEnabled(true).sequencesPlayed(2).build();
        service.updatePreferences(newPrefs);

        assertThat(show.getPreferences().getSequencesPlayed()).isEqualTo(5);
    }

    @Test
    void updatePreferences_nullViewerControlOnLegacyDoc_isNotTreatedAsAToggle() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().sequencesPlayed(5).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.updatePreferences(Preference.builder().viewerControlEnabled(false).sequencesPlayed(5).build());

        assertThat(show.getPreferences().getSequencesPlayed()).isEqualTo(5);
    }

    @Test
    void updatePreferences_resetsSequencesPlayed_whenViewerControlToggled() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlEnabled(false).sequencesPlayed(5).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.updatePreferences(Preference.builder().viewerControlEnabled(true).sequencesPlayed(5).build());

        assertThat(show.getPreferences().getSequencesPlayed()).isZero();
    }

    @Test
    void updatePreferences_preservesVotingWindowClocks_andPersistsDailyVoteLimit() {
        // #162 — votingWindowStartedAt and lastVoteCountedAt are the server-managed
        // vote-window clocks written by the viewer on votes, not in PreferenceInput,
        // so the UI sends them null. The mutation must preserve the existing values
        // (nulling them would open a fresh window and reset every viewer's daily-vote
        // cap + "votes left" countdown to full), while operator-set dailyVoteLimit
        // flows through.
        stubAuth();
        java.time.LocalDateTime windowStart = java.time.LocalDateTime.now().minusHours(3);
        java.time.LocalDateTime lastVote = java.time.LocalDateTime.now().minusMinutes(10);
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder()
                        .votingWindowStartedAt(windowStart)
                        .lastVoteCountedAt(lastVote)
                        .dailyVoteLimit(1)
                        .build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // As the UI sends it: dailyVoteLimit set, the #162 clocks absent.
        Preference newPrefs = Preference.builder().dailyVoteLimit(5).build();
        service.updatePreferences(newPrefs);

        assertThat(newPrefs.getVotingWindowStartedAt()).isEqualTo(windowStart);
        assertThat(newPrefs.getLastVoteCountedAt()).isEqualTo(lastVote);
        assertThat(show.getPreferences().getDailyVoteLimit()).isEqualTo(5);
    }

    // ---- updatePages / updatePsaSequences / updateSequences / updateSequenceGroups ----

    @Test
    void updatePages_setsListAndSaves_andReturnsPersistedPages() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        List<ViewerPage> pages = List.of(ViewerPage.builder().name("p1").active(true).html("h").build());
        List<ViewerPage> returned = service.updatePages(pages);

        // Contract: the service returns the persisted page list so the UI
        // can dispatch authoritative state including server-minted pageIds
        // (populated inside ViewerPageService.prepareForWrite, which is
        // mocked in this test — its own coverage lives in
        // ViewerPageServiceTest). Same list reference because prepareForWrite
        // mutates in place.
        assertThat(returned).isNotNull();
        assertThat(returned).isSameAs(pages);
        assertThat(show.getPages()).isSameAs(pages);
    }

    // ---- #191: per-show viewer page cap (reject only growth) ----

    private static List<ViewerPage> pageList(int count, String prefix) {
        List<ViewerPage> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(ViewerPage.builder().name(prefix + i).active(i == 0).html("h").build());
        }
        return list;
    }

    private Show stubShowWithPages(int storedCount) {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).pages(pageList(storedCount, "stored-")).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
        return show;
    }

    @Test
    void updatePages_atCap_isAccepted() {
        Show show = stubShowWithPages(4);
        List<ViewerPage> pages = pageList(ViewerPageService.MAX_PAGES_PER_SHOW, "p");

        assertThat(service.updatePages(pages)).isSameAs(pages);
        assertThat(show.getPages()).hasSize(5);
        verify(showRepository).save(show);
    }

    @Test
    void updatePages_growingPastCap_isRejected_andNothingSaved() {
        Show show = stubShowWithPages(5);
        List<ViewerPage> before = show.getPages();

        assertThatThrownBy(() -> service.updatePages(pageList(6, "p")))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.PAGE_LIMIT_REACHED.name());

        assertThat(show.getPages()).isSameAs(before).hasSize(5);
        verify(showRepository, never()).save(any(Show.class));
        verify(viewerPageService, never()).prepareForWrite(any(ViewerPage.class));
    }

    @Test
    void updatePages_grandfatheredOverCap_canSaveSameOrFewer_butNotGrow() {
        Show show = stubShowWithPages(7);

        // Same size as stored: allowed even though it's over the cap.
        assertThat(service.updatePages(pageList(7, "edit-"))).hasSize(7);
        assertThat(show.getPages()).hasSize(7);

        // Shrinking but still over the cap: allowed.
        assertThat(service.updatePages(pageList(6, "shrink-"))).hasSize(6);
        assertThat(show.getPages()).hasSize(6);
        verify(showRepository, times(2)).save(show);

        // Growing (relative to the now-stored 6) is rejected and not written.
        List<ViewerPage> stored = show.getPages();
        assertThatThrownBy(() -> service.updatePages(pageList(8, "grow-")))
                .hasMessage(StatusResponse.PAGE_LIMIT_REACHED.name());
        assertThat(show.getPages()).isSameAs(stored);
        verify(showRepository, times(2)).save(any(Show.class));
    }

    @Test
    void updatePages_grandfatheredOverCap_growingByOne_isRejected() {
        Show show = stubShowWithPages(7);

        assertThatThrownBy(() -> service.updatePages(pageList(8, "p")))
                .hasMessage(StatusResponse.PAGE_LIMIT_REACHED.name());
        assertThat(show.getPages()).hasSize(7);
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void updatePsaSequences_setsListAndSaves() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        List<PsaSequence> psas = List.of(PsaSequence.builder().name("psa-1").build());
        assertThat(service.updatePsaSequences(psas)).isTrue();
        assertThat(show.getPsaSequences()).isEqualTo(psas);
    }

    // #225: lastPlayed is server-owned. The client's copy is either stale (a
    // reorder after the plugin has played PSAs) or stamped from the browser's
    // local clock with no zone, which the server stores as UTC. An operator at
    // UTC+10 added PSAs stamped 10 hours in the future, so the plugin's
    // round-robin (min lastPlayed) picked the first PSA every tick all night.
    @Test
    void updatePsaSequences_keepsStoredLastPlayed_ignoringClientValue() {
        stubAuth();
        LocalDateTime stored = LocalDateTime.of(2026, 12, 6, 9, 5, 22);
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("psa-1").order(0).lastPlayed(stored).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        LocalDateTime staleClientValue = LocalDateTime.of(2026, 12, 5, 17, 13, 12);
        assertThat(service.updatePsaSequences(List.of(
                PsaSequence.builder().name("psa-1").order(3).lastPlayed(staleClientValue).build()))).isTrue();

        assertThat(show.getPsaSequences()).singleElement().satisfies(psa -> {
            assertThat(psa.getLastPlayed()).isEqualTo(stored);
            assertThat(psa.getOrder()).isEqualTo(3);
        });
    }

    @Test
    void updatePsaSequences_stampsNewPsaWithServerTime_ignoringClientValue() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).psaSequences(new ArrayList<>()).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        LocalDateTime before = LocalDateTime.now();
        LocalDateTime browserLocalAheadOfUtc = before.plusHours(10);
        assertThat(service.updatePsaSequences(List.of(
                PsaSequence.builder().name("psa-new").lastPlayed(browserLocalAheadOfUtc).build()))).isTrue();
        LocalDateTime after = LocalDateTime.now();

        assertThat(show.getPsaSequences()).singleElement()
                .extracting(PsaSequence::getLastPlayed)
                .satisfies(lp -> assertThat(lp).isBetween(before, after));
    }

    // ---- PSA-v2 PR-5 mutations: updatePsaEnabled / setNextPsaOverride /
    //                            setRequestLeaderSequence / setVoteLeaderSequence

    @Test
    void updatePsaEnabled_flipsEnabledFlag_byName() {
        stubAuth();
        PsaSequence p1 = PsaSequence.builder().name("psa-1").enabled(true).build();
        PsaSequence p2 = PsaSequence.builder().name("psa-2").enabled(true).build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .psaSequences(new ArrayList<>(List.of(p1, p2)))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.updatePsaEnabled("psa-2", false)).isTrue();
        // Only the matching row flips; the others are untouched.
        assertThat(p1.getEnabled()).isTrue();
        assertThat(p2.getEnabled()).isFalse();
        verify(showRepository).save(show);
    }

    @Test
    void updatePsaEnabled_rejects_whenNameNotInList() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("psa-1").enabled(true).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.updatePsaEnabled("not-a-real-psa", false))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.INVALID_PSA_NAME.name());
        // Nothing saved on rejection — the operator should fix the input
        // and try again.
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void updatePsaEnabled_rejects_whenPsaListNull() {
        stubAuth();
        // Pre-PR-1 documents may not have a psaSequences list at all.
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.updatePsaEnabled("anything", true))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.INVALID_PSA_NAME.name());
    }

    @Test
    void setNextPsaOverride_injectsPsa_intoJukeboxQueueImmediately_atFrontOfQueue() {
        // PSA-v2 Q7 (revised): the mutation injects the PSA at mutation time.
        // Review item 3: it now writes via atomic MongoTemplate updates — a
        // dedup/stamp step then an inject step — instead of a full-document
        // save(), so we assert on the captured Update operations.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("Donation").enabled(true).build())))
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Donation").index(7).build())))
                .requests(new ArrayList<>(List.of(
                        Request.builder().position(2).sequence(Sequence.builder().name("Existing").build()).build())))
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setNextPsaOverride("Donation")).isTrue();

        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), updates.capture(), eq(Show.class));
        Update dedup = updates.getAllValues().get(0);
        Update inject = updates.getAllValues().get(1);

        // Step 1 dedups any prior OVERRIDE request + override vote, stamps
        // lastPlayed, and clears the safety-net field.
        assertThat(op(dedup, "$pull")).containsKey("requests");
        assertThat(op(dedup, "$pull")).containsKey("votes");
        assertThat(op(dedup, "$set")).containsKey("psaSequences.$[psa].lastPlayed");
        assertThat(op(dedup, "$set")).containsKey("nextPsaOverride");

        // Step 2 pushes the override request (OVERRIDE marker, min-1 = 1) and
        // its parity vote (marked so it can be cancelled).
        Request pushedRequest = (Request) op(inject, "$push").get("requests");
        assertThat(pushedRequest.getViewerRequested()).isEqualTo("OVERRIDE");
        assertThat(pushedRequest.getPosition()).isEqualTo(1);
        Vote pushedVote = (Vote) op(inject, "$push").get("votes");
        assertThat(pushedVote.getVotes()).isEqualTo(2000);
        assertThat(pushedVote.getOwnerOverride()).isTrue();

        // No full-document save — the whole point of item 3.
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void setNextPsaOverride_fallsBackToFieldSet_whenSequenceMissingFromFppList() {
        // PSA exists in psaSequences but the FPP-synced sequence isn't present
        // (likely a stale config). Falls back to the safety-net field-set so
        // handlePsaOverride can warn-and-clear on next tick — one atomic $set,
        // no injection.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("Donation").enabled(true).build())))
                .sequences(new ArrayList<>())
                .requests(new ArrayList<>())
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setNextPsaOverride("Donation")).isTrue();

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(1)).updateFirst(any(Query.class), update.capture(), eq(Show.class));
        assertThat(op(update.getValue(), "$set").get("nextPsaOverride")).isEqualTo("Donation");
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void setNextPsaOverride_addsMarkedVote_inVotingMode_andNoRequest() {
        // Voting mode: the override is a vote, not a request. Review item 8 —
        // it must be marked ownerOverride so cancel/dedup can pull it.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.VOTING).build())
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("Donation").enabled(true).build())))
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Donation").index(7).build())))
                .requests(new ArrayList<>())
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setNextPsaOverride("Donation")).isTrue();

        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), updates.capture(), eq(Show.class));
        Update inject = updates.getAllValues().get(1);
        Vote pushedVote = (Vote) op(inject, "$push").get("votes");
        assertThat(pushedVote.getVotes()).isEqualTo(2000);
        assertThat(pushedVote.getSequence().getName()).isEqualTo("Donation");
        assertThat(pushedVote.getOwnerOverride()).isTrue();
        // No request push in voting mode.
        assertThat(op(inject, "$push").containsKey("requests")).isFalse();
        verify(showRepository, never()).save(any(Show.class));
    }

    // ---- #167 forceNextSong (arbitrary-song force-to-top, stat-neutral) ----

    @Test
    void forceNextSong_jukebox_injectsAtFront_withTopPriorityOverride() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Dedication").index(7).active(true).build())))
                .requests(new ArrayList<>(List.of(
                        Request.builder().position(2).sequence(Sequence.builder().name("Existing").build()).build())))
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.forceNextSong("Dedication")).isTrue();

        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), updates.capture(), eq(Show.class));
        Update inject = updates.getAllValues().get(1);
        Request pushedRequest = (Request) op(inject, "$push").get("requests");
        assertThat(pushedRequest.getViewerRequested()).isEqualTo("OVERRIDE");
        assertThat(pushedRequest.getPosition()).isEqualTo(1); // min(2) - 1
        Vote pushedVote = (Vote) op(inject, "$push").get("votes");
        assertThat(pushedVote.getVotes()).isEqualTo(2100); // above group(2099)/leader(2001)/PSA(2000)
        assertThat(pushedVote.getOwnerOverride()).isTrue();
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void forceNextSong_voting_addsTopPriorityOverrideVote_noRequest() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.VOTING).build())
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Dedication").index(7).active(true).build())))
                .requests(new ArrayList<>())
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.forceNextSong("Dedication")).isTrue();

        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(2)).updateFirst(any(Query.class), updates.capture(), eq(Show.class));
        Update inject = updates.getAllValues().get(1);
        Vote pushedVote = (Vote) op(inject, "$push").get("votes");
        assertThat(pushedVote.getVotes()).isEqualTo(2100);
        assertThat(pushedVote.getSequence().getName()).isEqualTo("Dedication");
        assertThat(pushedVote.getOwnerOverride()).isTrue();
        assertThat(op(inject, "$push").containsKey("requests")).isFalse();
    }

    @Test
    void forceNextSong_unknownOrInactiveSequence_throws() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.VOTING).build())
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Inactive").index(1).active(false).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.forceNextSong("Ghost")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> service.forceNextSong("Inactive")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void forceNextSong_blank_cancelsPendingOverride() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.forceNextSong(null)).isTrue();

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(1)).updateFirst(any(Query.class), update.capture(), eq(Show.class));
        assertThat(op(update.getValue(), "$pull")).containsKey("requests");
        assertThat(op(update.getValue(), "$pull")).containsKey("votes");
    }

    @Test
    void setNextPsaOverride_replacesPriorOverride_onSecondCall_latestClickWins() {
        // Click PSA A → click PSA B. Single-shot: each call's dedup step pulls
        // any prior override (request + vote) before injecting the new one, so
        // the latest click wins atomically rather than piling up.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("PSA_A").enabled(true).build(),
                        PsaSequence.builder().name("PSA_B").enabled(true).build())))
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("PSA_A").index(7).build(),
                        Sequence.builder().name("PSA_B").index(8).build())))
                .requests(new ArrayList<>())
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.setNextPsaOverride("PSA_A");
        service.setNextPsaOverride("PSA_B");

        // Two calls × (dedup + inject) = 4 atomic updates.
        ArgumentCaptor<Update> updates = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(4)).updateFirst(any(Query.class), updates.capture(), eq(Show.class));
        Request firstInject = (Request) op(updates.getAllValues().get(1), "$push").get("requests");
        Request secondInject = (Request) op(updates.getAllValues().get(3), "$push").get("requests");
        assertThat(firstInject.getSequence().getName()).isEqualTo("PSA_A");
        // The second call's dedup step pulls the prior OVERRIDE before injecting.
        assertThat(op(updates.getAllValues().get(2), "$pull")).containsKey("requests");
        assertThat(secondInject.getSequence().getName()).isEqualTo("PSA_B");
    }

    @Test
    void setNextPsaOverride_rejects_whenNameDoesNotMatchAnyPsa() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .psaSequences(new ArrayList<>(List.of(
                        PsaSequence.builder().name("Donation").enabled(true).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.setNextPsaOverride("Not a PSA"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.INVALID_PSA_NAME.name());
        // Nothing written on rejection.
        verify(mongoTemplate, never()).updateFirst(any(Query.class), any(Update.class), eq(Show.class));
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void setNextPsaOverride_cancel_pullsOverrideRequestAndVote_andClearsField_whenNameIsNull() {
        // Cancel (item 8): pull the OVERRIDE-marked request AND the
        // ownerOverride vote (voting-mode overrides leave only a vote), and
        // clear the safety-net field — all in one atomic update.
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .nextPsaOverride("PreviouslySet")
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setNextPsaOverride(null)).isTrue();

        ArgumentCaptor<Update> update = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate, times(1)).updateFirst(any(Query.class), update.capture(), eq(Show.class));
        Document pull = op(update.getValue(), "$pull");
        assertThat(((Document) pull.get("requests")).get("viewerRequested")).isEqualTo("OVERRIDE");
        assertThat(((Document) pull.get("votes")).get("ownerOverride")).isEqualTo(true);
        assertThat(op(update.getValue(), "$set")).containsKey("nextPsaOverride");
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void setNextPsaOverride_cancel_whenNameIsBlank() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .nextPsaOverride("PreviouslySet")
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setNextPsaOverride("")).isTrue();
        // Blank is treated like null — one cancel update, no save.
        verify(mongoTemplate, times(1)).updateFirst(any(Query.class), any(Update.class), eq(Show.class));
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void setRequestLeaderSequence_setsField_andClearsOnNull() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setRequestLeaderSequence("Bumper Intro")).isTrue();
        assertThat(show.getRequestLeaderSequence()).isEqualTo("Bumper Intro");

        // Pass null to clear — service treats null/blank uniformly.
        assertThat(service.setRequestLeaderSequence(null)).isTrue();
        assertThat(show.getRequestLeaderSequence()).isNull();
    }

    @Test
    void setVoteLeaderSequence_setsField_andClearsOnBlank() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.setVoteLeaderSequence("Vote Winner Bumper")).isTrue();
        assertThat(show.getVoteLeaderSequence()).isEqualTo("Vote Winner Bumper");

        assertThat(service.setVoteLeaderSequence("   ")).isTrue();
        assertThat(show.getVoteLeaderSequence()).isNull();
    }

    @Test
    void newMutations_throwUnexpected_whenShowMissing() {
        stubAuth();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePsaEnabled("x", true))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
        assertThatThrownBy(() -> service.setNextPsaOverride("x"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
        assertThatThrownBy(() -> service.setRequestLeaderSequence("x"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
        assertThatThrownBy(() -> service.setVoteLeaderSequence("x"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
    }

    @Test
    void updateSequences_dedupesViaSet_andSaves() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Sequence a = Sequence.builder().name("alpha").order(1).build();
        Sequence b = Sequence.builder().name("beta").order(2).build();
        // Dup with identical fields — Set should collapse the two.
        List<Sequence> seqs = new ArrayList<>(List.of(a, b, a));
        service.updateSequences(seqs);
        assertThat(show.getSequences()).hasSize(2);
    }

    @Test
    void updateSequences_preservesPlaysToday_fromExistingByName() {
        // #163 — playsToday is the plugins-api per-song nightly counter, not in the
        // sequence input, so the UI sends it null. The full-array replace must
        // preserve each song's existing value (matched case-insensitively by name)
        // so saving the sequence list mid-show (e.g. assigning a category via the
        // #128 Categories UI) doesn't reset every song's nightly tally. Net-new
        // sequences with no prior match keep whatever they came in with (null).
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .sequences(new ArrayList<>(List.of(
                        Sequence.builder().name("Carol").playsToday(3).build(),
                        Sequence.builder().name("Sleigh").playsToday(1).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // As the UI sends it: playsToday absent; "carol" differs in case to prove
        // the match is case-insensitive; "Frosty" is net-new (no prior tally).
        List<Sequence> incoming = new ArrayList<>(List.of(
                Sequence.builder().name("carol").category("Christmas").build(),
                Sequence.builder().name("Sleigh").category("Christmas").build(),
                Sequence.builder().name("Frosty").category("Christmas").build()));
        service.updateSequences(incoming);

        // Build the lookup with a null-tolerant put (Collectors.toMap rejects the
        // null playsToday that net-new "Frosty" legitimately carries).
        java.util.Map<String, Integer> savedByName = new java.util.HashMap<>();
        show.getSequences().forEach(s ->
                savedByName.put(s.getName().toLowerCase(java.util.Locale.ROOT), s.getPlaysToday()));
        assertThat(savedByName.get("carol")).isEqualTo(3);  // preserved (case-insensitive match)
        assertThat(savedByName.get("sleigh")).isEqualTo(1); // preserved
        assertThat(savedByName.get("frosty")).isNull();     // net-new, no prior tally
    }

    @Test
    void updateSequenceGroups_setsListAndSaves() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        List<SequenceGroup> groups = List.of(SequenceGroup.builder().name("g1").build());
        assertThat(service.updateSequenceGroups(groups)).isTrue();
        assertThat(show.getSequenceGroups()).isEqualTo(groups);
    }

    @Test
    void updateCategories_setsListAndSaves() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        List<Category> categories = List.of(Category.builder().name("Christmas").requestLimit(5).build());
        assertThat(service.updateCategories(categories)).isTrue();
        assertThat(show.getCategories()).isEqualTo(categories);
    }

    @Test
    void updateCategories_deleteCategory_cascadeClearsOnlyRemovedMembers() {
        stubAuth();
        Sequence s1 = Sequence.builder().name("s1").category("Christmas").build();
        Sequence s2 = Sequence.builder().name("s2").category("NonChristmas").build();
        Sequence s3 = Sequence.builder().name("s3").category("Freetext").build(); // never a managed entity
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .categories(new ArrayList<>(List.of(
                        Category.builder().name("Christmas").build(),
                        Category.builder().name("NonChristmas").build())))
                .sequences(new ArrayList<>(List.of(s1, s2, s3)))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // Delete "NonChristmas" (incoming keeps only Christmas).
        service.updateCategories(new ArrayList<>(List.of(Category.builder().name("Christmas").build())));

        assertThat(s1.getCategory()).isEqualTo("Christmas"); // kept (still a category)
        assertThat(s2.getCategory()).isNull();               // cascade-cleared (removed)
        assertThat(s3.getCategory()).isEqualTo("Freetext");  // free-text label preserved
        verify(showRepository).save(show);
    }

    @Test
    void updateSequenceGroups_deleteGroup_cascadeClearsOnlyRemovedMembers() {
        stubAuth();
        Sequence s1 = Sequence.builder().name("s1").group("GroupA").build();
        Sequence s2 = Sequence.builder().name("s2").group("GroupB").build();
        Sequence s3 = Sequence.builder().name("s3").group("Freetext").build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .sequenceGroups(new ArrayList<>(List.of(
                        SequenceGroup.builder().name("GroupA").build(),
                        SequenceGroup.builder().name("GroupB").build())))
                .sequences(new ArrayList<>(List.of(s1, s2, s3)))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        // Delete "GroupB" — its members must become ungrouped, not orphaned/vanished.
        service.updateSequenceGroups(new ArrayList<>(List.of(SequenceGroup.builder().name("GroupA").build())));

        assertThat(s1.getGroup()).isEqualTo("GroupA"); // kept
        assertThat(s2.getGroup()).isNull();            // cascade-cleared
        assertThat(s3.getGroup()).isEqualTo("Freetext"); // free-text label preserved
        verify(showRepository).save(show);
    }

    // ---- deleteAccount ----

    @Test
    void deleteAccount_invokesDeleteByShowToken() {
        stubAuth();
        assertThat(service.deleteAccount()).isTrue();
        verify(showRepository).deleteByShowToken(SHOW_TOKEN);
    }

    // ---- playSequenceFromControlPanel ----

    @Test
    void playSequenceFromControlPanel_jukeboxMode_addsOwnerRequest() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .requests(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Sequence seq = Sequence.builder().name("Carol").displayName("Carol of the Bells").build();
        assertThat(service.playSequenceFromControlPanel(seq)).isTrue();
        assertThat(show.getRequests()).hasSize(1);
        assertThat(show.getRequests().get(0).getOwnerRequested()).isTrue();
        assertThat(show.getRequests().get(0).getPosition()).isZero();
    }

    @Test
    void playSequenceFromControlPanel_jukeboxMode_throws_whenOwnerAlreadyRequested() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.JUKEBOX).build())
                .requests(new ArrayList<>(List.of(
                        Request.builder().ownerRequested(true).position(1).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.playSequenceFromControlPanel(Sequence.builder().name("S").build()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.OWNER_REQUESTED.name());
    }

    @Test
    void playSequenceFromControlPanel_votingMode_addsOwnerVote_with1000Votes() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.VOTING).build())
                .votes(new ArrayList<>())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        Sequence seq = Sequence.builder().name("X").build();
        assertThat(service.playSequenceFromControlPanel(seq)).isTrue();
        assertThat(show.getVotes()).hasSize(1);
        Vote v = show.getVotes().get(0);
        assertThat(v.getOwnerVoted()).isTrue();
        assertThat(v.getVotes()).isEqualTo(1000);
    }

    @Test
    void playSequenceFromControlPanel_votingMode_throws_whenOwnerAlreadyVoted() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .preferences(Preference.builder().viewerControlMode(ViewerControlMode.VOTING).build())
                .votes(new ArrayList<>(List.of(Vote.builder().ownerVoted(true).votes(1000).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThatThrownBy(() -> service.playSequenceFromControlPanel(Sequence.builder().name("Y").build()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.OWNER_REQUESTED.name());
    }

    // ---- deleteSingleRequest / deleteNowPlaying / deleteAllRequests / resetAllVotes ----

    @Test
    void deleteSingleRequest_removesByPosition_reindexes_andSetsPlayingNextToFirstRemaining() {
        stubAuth();
        Sequence s1 = Sequence.builder().name("a").displayName("Alpha").build();
        Sequence s2 = Sequence.builder().name("b").displayName("Beta").build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .requests(new ArrayList<>(List.of(
                        Request.builder().sequence(s1).position(1).build(),
                        Request.builder().sequence(s2).position(2).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.deleteSingleRequest(1);
        assertThat(show.getRequests()).hasSize(1);
        // Position renumbered to 1.
        assertThat(show.getRequests().get(0).getPosition()).isEqualTo(1);
        // PlayingNext == first remaining displayName.
        assertThat(show.getPlayingNext()).isEqualTo("Beta");
    }

    @Test
    void deleteSingleRequest_clearsPlayingNext_whenLastRequestGone() {
        stubAuth();
        Sequence s1 = Sequence.builder().name("a").displayName("Alpha").build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .playingNext("Alpha")
                .requests(new ArrayList<>(List.of(
                        Request.builder().sequence(s1).position(1).build())))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.deleteSingleRequest(1);
        assertThat(show.getRequests()).isEmpty();
        assertThat(show.getPlayingNext()).isEmpty();
    }

    @Test
    void deleteNowPlaying_clearsAllThreeNowPlayingFields() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .playingNow("now").playingNext("nxt").playingNextFromSchedule("sched").build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.deleteNowPlaying();
        assertThat(show.getPlayingNow()).isEmpty();
        assertThat(show.getPlayingNext()).isEmpty();
        assertThat(show.getPlayingNextFromSchedule()).isEmpty();
    }

    @Test
    void deleteAllRequests_clearsRequests_andResetsVisibilityCountsOnSequencesAndGroups() {
        stubAuth();
        Sequence s = Sequence.builder().name("a").visibilityCount(5).build();
        SequenceGroup g = SequenceGroup.builder().name("g").visibilityCount(7).build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .playingNext("Alpha")
                .requests(new ArrayList<>(List.of(Request.builder().build())))
                .sequences(new ArrayList<>(List.of(s)))
                .sequenceGroups(new ArrayList<>(List.of(g)))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.deleteAllRequests();

        assertThat(show.getRequests()).isEmpty();
        assertThat(show.getPlayingNext()).isEmpty();
        assertThat(show.getSequences().get(0).getVisibilityCount()).isZero();
        assertThat(show.getSequenceGroups().get(0).getVisibilityCount()).isZero();
    }

    @Test
    void resetAllVotes_clearsVotes_andResetsVisibilityCounts() {
        stubAuth();
        Sequence s = Sequence.builder().name("a").visibilityCount(5).build();
        SequenceGroup g = SequenceGroup.builder().name("g").visibilityCount(2).build();
        Show show = Show.builder().showToken(SHOW_TOKEN)
                .votes(new ArrayList<>(List.of(Vote.builder().votes(3).build())))
                .pickedVoters(new ArrayList<>(List.of("1.2.3.4")))
                .sequences(new ArrayList<>(List.of(s)))
                .sequenceGroups(new ArrayList<>(List.of(g)))
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        service.resetAllVotes();

        assertThat(show.getVotes()).isEmpty();
        assertThat(show.getPickedVoters()).isNull();
        assertThat(show.getSequences().get(0).getVisibilityCount()).isZero();
        assertThat(show.getSequenceGroups().get(0).getVisibilityCount()).isZero();
    }

    // ---- purgeStats / deleteStatsWithinRange ----

    @Test
    void purgeStats_delegatesToPurgeStatsForShow_onCurrentShow() {
        stubAuth();
        Stat stat = Stat.builder()
                .page(new ArrayList<>(List.of(
                        Stat.Page.builder().ip("1").dateTime(LocalDateTime.now().minusMonths(20)).build())))
                .jukebox(new ArrayList<>()).voting(new ArrayList<>()).votingWin(new ArrayList<>())
                .build();
        Show show = Show.builder().showToken(SHOW_TOKEN).stats(stat).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        assertThat(service.purgeStats()).isTrue();
        assertThat(show.getStats().getPage()).isEmpty();
    }

    @Test
    void deleteStatsWithinRange_dropsEntriesStrictlyInsideTheWindow() {
        stubAuth();
        ZoneId tz = ZoneId.of("America/Chicago");
        LocalDateTime in = ZonedDateTime.of(2025, 10, 15, 12, 0, 0, 0, tz).toLocalDateTime();
        LocalDateTime out = ZonedDateTime.of(2024, 6, 1, 12, 0, 0, 0, tz).toLocalDateTime();

        Stat stat = Stat.builder()
                .page(new ArrayList<>(List.of(
                        Stat.Page.builder().ip("in").dateTime(in).build(),
                        Stat.Page.builder().ip("out").dateTime(out).build())))
                .jukebox(new ArrayList<>()).voting(new ArrayList<>()).votingWin(new ArrayList<>())
                .build();
        Show show = Show.builder().showToken(SHOW_TOKEN).stats(stat).build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));

        long start = ZonedDateTime.of(2025, 10, 1, 0, 0, 0, 0, tz).toInstant().toEpochMilli();
        long end = ZonedDateTime.of(2025, 10, 31, 0, 0, 0, 0, tz).toInstant().toEpochMilli();

        assertThat(service.deleteStatsWithinRange(start, end, "America/Chicago")).isTrue();

        // The in-window entry was removed; the out-of-window entry kept.
        assertThat(show.getStats().getPage()).extracting(Stat.Page::getIp).containsExactly("out");
    }

    @Test
    void deleteStatsWithinRange_throwsShowNotFound_whenMissing() {
        stubAuth();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteStatsWithinRange(1L, 2L, "UTC"))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.SHOW_NOT_FOUND.name());
    }

    // ---- adminUpdateShow ----
    //
    // These pin the targeted-update contract that replaced the full-document
    // save(). The old implementation erased every field absent from ShowInput
    // (stats, viewerSessions, notifications, heartbeat state, the PRD-013
    // consent pair) on every admin edit; the tests it had only pinned
    // id/password carry-over, which is why the wipe ran unnoticed.

    @Test
    void adminUpdateShow_writesOnlyProvidedFields_neverServerOwnedState() {
        // password set on the incoming object simulates a crafted payload —
        // ShowInput has no password field, but defense-in-depth: nothing the
        // caller sends may reach password/mfa/consent/telemetry.
        Show incoming = Show.builder().showToken("tok-admin")
                .email("changed@x.com").password("attack-pw").build();

        assertThat(service.adminUpdateShow(incoming)).isTrue();

        verify(showRepository, never()).save(any(Show.class));
        verify(showRepository, never()).findByShowToken(any());
        ArgumentCaptor<org.springframework.data.mongodb.core.query.Update> cap =
                ArgumentCaptor.forClass(org.springframework.data.mongodb.core.query.Update.class);
        verify(mongoTemplate).updateFirst(
                any(org.springframework.data.mongodb.core.query.Query.class),
                cap.capture(), eq(Show.class));
        Document set = cap.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(set).containsEntry("email", "changed@x.com");
        assertThat(set).doesNotContainKeys(
                "password", "mfa", "serviceToken", "id", "_id",
                "stats", "viewerSessions", "showNotifications",
                "heartbeatGaps", "versionChanges", "lastFppHeartbeat",
                "marketingOptIn", "optInUpdatedAt",
                "passwordResetLink", "passwordResetExpiry");
    }

    @Test
    void adminUpdateShow_nullInputFields_leaveStoredValuesUntouched() {
        Show incoming = Show.builder().showToken("tok-admin")
                .showName("Renamed").build(); // everything else null

        assertThat(service.adminUpdateShow(incoming)).isTrue();

        ArgumentCaptor<org.springframework.data.mongodb.core.query.Update> cap =
                ArgumentCaptor.forClass(org.springframework.data.mongodb.core.query.Update.class);
        verify(mongoTemplate).updateFirst(
                any(org.springframework.data.mongodb.core.query.Query.class),
                cap.capture(), eq(Show.class));
        Document set = cap.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(set.keySet()).containsExactly("showName");
    }

    @Test
    void adminUpdateShow_tokenOnlyPayload_writesNothing() {
        assertThat(service.adminUpdateShow(Show.builder().showToken("tok-admin").build())).isTrue();
        verify(mongoTemplate, never()).updateFirst(
                any(org.springframework.data.mongodb.core.query.Query.class),
                any(org.springframework.data.mongodb.core.query.Update.class), eq(Show.class));
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void adminUpdateShow_blankToken_isQuietNoop() {
        assertThat(service.adminUpdateShow(Show.builder().email("x@y.z").build())).isTrue();
        verify(mongoTemplate, never()).updateFirst(
                any(org.springframework.data.mongodb.core.query.Query.class),
                any(org.springframework.data.mongodb.core.query.Update.class), eq(Show.class));
        verify(showRepository, never()).save(any(Show.class));
    }

    // ---- notification mutations ----

    @Test
    void createNotification_assignsUuid_createdDate_andAdminType() {
        Notification n = Notification.builder().subject("S").preview("P").message("M").build();

        assertThat(service.createNotification(n)).isTrue();
        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(saved.capture());
        assertThat(saved.getValue().getUuid()).isNotNull().isNotEmpty();
        assertThat(saved.getValue().getCreatedDate()).isNotNull();
        assertThat(saved.getValue().getType()).isEqualTo(NotificationType.ADMIN);
    }

    @Test
    void deleteNotification_delegatesToRepository() {
        assertThat(service.deleteNotification("uuid-1")).isTrue();
        verify(notificationRepository).deleteByUuid("uuid-1");
    }

    @Test
    void updateNotification_updatesUserFacingFields_keepsUuidAndCreatedDate() {
        LocalDateTime created = LocalDateTime.now().minusDays(1);
        Notification existing = Notification.builder()
                .uuid("uuid-1").type(NotificationType.ADMIN).createdDate(created)
                .subject("old-s").preview("old-p").message("old-m").link("old-l").build();
        when(notificationRepository.findByUuid("uuid-1")).thenReturn(Optional.of(existing));

        Notification incoming = Notification.builder()
                .subject("new-s").preview("new-p").message("new-m").link("new-l").build();
        assertThat(service.updateNotification("uuid-1", incoming)).isTrue();

        ArgumentCaptor<Notification> saved = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).save(saved.capture());
        Notification s = saved.getValue();
        // Immutable fields preserved (issue #PRD-004).
        assertThat(s.getUuid()).isEqualTo("uuid-1");
        assertThat(s.getType()).isEqualTo(NotificationType.ADMIN);
        assertThat(s.getCreatedDate()).isEqualTo(created);
        // Mutable user-facing fields updated.
        assertThat(s.getSubject()).isEqualTo("new-s");
        assertThat(s.getPreview()).isEqualTo("new-p");
        assertThat(s.getMessage()).isEqualTo("new-m");
        assertThat(s.getLink()).isEqualTo("new-l");
    }

    @Test
    void updateNotification_throws_whenUuidUnknown() {
        when(notificationRepository.findByUuid("missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateNotification("missing", Notification.builder().build()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage(StatusResponse.UNEXPECTED_ERROR.name());
    }

    @Test
    void createNotificationForUser_appendsToShowNotifications() {
        Show show = Show.builder().showSubdomain("sub").showNotifications(null).build();
        when(showRepository.findByShowSubdomain("sub")).thenReturn(Optional.of(show));

        Notification n = Notification.builder().subject("S").preview("P").message("M").build();
        assertThat(service.createNotificationForUser(n, "sub")).isTrue();
        // List was lazily created, with one entry.
        assertThat(show.getShowNotifications()).hasSize(1);
        ShowNotification sn = show.getShowNotifications().get(0);
        assertThat(sn.getNotification().getSubject()).isEqualTo("S");
        assertThat(sn.getNotification().getType()).isEqualTo(NotificationType.USER);
        assertThat(sn.getRead()).isFalse();
        assertThat(sn.getDeleted()).isFalse();
        verify(showRepository).save(show);
    }

    @Test
    void createNotificationForUser_returnsFalse_whenSubdomainUnknown() {
        when(showRepository.findByShowSubdomain("missing")).thenReturn(Optional.empty());
        assertThat(service.createNotificationForUser(Notification.builder().build(), "missing")).isFalse();
        verify(showRepository, never()).save(any(Show.class));
    }

    @Test
    void buildShowNotification_initializesEmptyList_thenAppends() {
        Show show = Show.builder().showNotifications(null).build();
        Notification n = Notification.builder().subject("s").build();
        service.buildShowNotification(n, show, NotificationType.FPP_HEALTH);
        assertThat(show.getShowNotifications()).hasSize(1);
        assertThat(show.getShowNotifications().get(0).getNotification().getType())
                .isEqualTo(NotificationType.FPP_HEALTH);
    }

    // ---- updatePreferences (#181: unusable IP rules are dropped, but visibly) ----

    private static LinkedHashSet<String> ips(String... values) {
        return new LinkedHashSet<>(java.util.Arrays.asList(values));
    }

    private void stubShowForIpRules() {
        stubAuth();
        Show show = Show.builder().showToken(SHOW_TOKEN).showSubdomain("holtzlights")
                .preferences(Preference.builder().viewerControlEnabled(false).build())
                .build();
        when(showRepository.findByShowToken(SHOW_TOKEN)).thenReturn(Optional.of(show));
    }

    @Test
    void updatePreferences_keepsUsableIpRules_andDropsUnusableOnes() {
        stubShowForIpRules();
        Preference prefs = Preference.builder().viewerControlEnabled(false)
                .blockedViewerIps(ips("10.0.0.1", "192.168.1.*", "203.0.113.0/24"))
                .votingExemptIps(ips("10.0.0.1-10.0.0.50", "my office"))
                .statsExcludedIps(ips(" 2001:db8::1 "))
                .build();

        service.updatePreferences(prefs);

        assertThat(prefs.getBlockedViewerIps()).containsExactly("10.0.0.1", "203.0.113.0/24");
        assertThat(prefs.getVotingExemptIps()).containsExactly("10.0.0.1-10.0.0.50");
        assertThat(prefs.getStatsExcludedIps()).containsExactly("2001:db8::1");
    }

    @Test
    void updatePreferences_keepsNullIpListsNull_andEmptyListsEmpty() {
        stubShowForIpRules();
        Preference prefs = Preference.builder().viewerControlEnabled(false)
                .blockedViewerIps(null)
                .votingExemptIps(ips())
                .build();

        service.updatePreferences(prefs);

        assertThat(prefs.getBlockedViewerIps()).isNull();
        assertThat(prefs.getVotingExemptIps()).isEmpty();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void updatePreferences_logsOneWarnPerList_namingShowAndRejectedEntries(CapturedOutput out) {
        stubShowForIpRules();
        Preference prefs = Preference.builder().viewerControlEnabled(false)
                .blockedViewerIps(ips("10.0.0.1", "192.168.1.*", "999.1.1.1"))
                .statsExcludedIps(ips("10.0.0.2"))
                .build();

        service.updatePreferences(prefs);

        assertThat(out.getOut()).contains("ip_rules_dropped")
                .contains("show=holtzlights")
                .contains("field=blockedViewerIps")
                .contains("count=2")
                .contains("192.168.1.*")
                .contains("999.1.1.1");
        // Nothing dropped from the other lists, so nothing logged for them.
        assertThat(out.getOut()).doesNotContain("field=statsExcludedIps");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void updatePreferences_doesNotLog_whenEveryIpRuleIsUsable(CapturedOutput out) {
        stubShowForIpRules();
        service.updatePreferences(Preference.builder().viewerControlEnabled(false)
                .blockedViewerIps(ips("10.0.0.1", "203.0.113.0/24")).build());

        assertThat(out.getOut()).doesNotContain("ip_rules_dropped");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void updatePreferences_neutralisesControlCharactersInLoggedEntries(CapturedOutput out) {
        // The API is reachable directly with a bearer token, so a rejected
        // entry is attacker-controlled text. It must not forge log lines.
        stubShowForIpRules();
        service.updatePreferences(Preference.builder().viewerControlEnabled(false)
                .blockedViewerIps(ips("bad\nFAKE level=ERROR")).build());

        assertThat(out.getOut()).contains("ip_rules_dropped").doesNotContain("bad\nFAKE");
    }
}
