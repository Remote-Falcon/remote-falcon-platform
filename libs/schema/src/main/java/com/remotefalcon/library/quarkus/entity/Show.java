package com.remotefalcon.library.quarkus.entity;

import com.remotefalcon.library.enums.ShowRole;
import com.remotefalcon.library.models.*;
import io.quarkus.mongodb.panache.common.MongoEntity;
import lombok.*;
import io.quarkus.mongodb.panache.PanacheMongoEntity;
import org.bson.codecs.pojo.annotations.BsonIgnore;
import org.eclipse.microprofile.graphql.Description;
import org.eclipse.microprofile.graphql.Ignore;
import org.eclipse.microprofile.graphql.Type;

import java.time.LocalDateTime;
import java.util.List;

@Data
@Builder
@EqualsAndHashCode(callSuper = true)
@Type
@Description("Top level Show details")
@MongoEntity(collection = "show")
@NoArgsConstructor
@AllArgsConstructor
public class Show extends PanacheMongoEntity {
    private String showToken;
    private String email;
    @Ignore
    private String password;
    private String showName;
    private String showSubdomain;
    private Boolean emailVerified;
    private LocalDateTime createdDate;
    private LocalDateTime lastLoginDate;
    private LocalDateTime expireDate;
    private String pluginVersion;
    private String fppVersion;
    private String lastLoginIp;
    private ShowRole showRole;
    private String passwordResetLink;
    private LocalDateTime passwordResetExpiry;

    private ApiAccess apiAccess;
    private UserProfile userProfile;
    private Preference preferences;
    private List<Sequence> sequences;
    private List<SequenceGroup> sequenceGroups;
    private List<Category> categories;
    private List<PsaSequence> psaSequences;
    private List<ViewerPage> pages;
    private Stat stats;
    private List<Request> requests;
    private List<Vote> votes;
    // Voter IPs whose vote already won this round. Picking a winner removes its
    // vote entry (and the IPs on it), so without this those viewers could vote
    // again before the song changes. plugins-api adds them when it picks the
    // winner and clears the list at the song change, alongside every entry's
    // viewersVoted. The viewer's one-vote-per-round check reads both.
    @Ignore
    private List<String> pickedVoters;
    private List<ActiveViewer> activeViewers;
    // PRD A1 — viewer session history (see ViewerSession + Show.java).
    private List<ViewerSession> viewerSessions;
    private String playingNow;
    private String playingNext;
    private String playingNextFromSchedule;
    private Sequence playingNowSequence;
    private Sequence playingNextSequence;
    private LocalDateTime lastFppHeartbeat;
    // PRD V17 — rolling 30-day log of windows where heartbeats were absent
    // for >5 minutes. Maintained by plugins-api on each fppHeartbeat write
    // (gap detection + prune-older-than-30-days in the same call).
    private List<HeartbeatGap> heartbeatGaps;
    // PRD V18 — rolling 365-day log of plugin/FPP version transitions.
    // Maintained by plugins-api on every pluginVersion call when the
    // reported version differs from the current stored value.
    private List<VersionChange> versionChanges;

    private List<ShowNotification> showNotifications;

    // PSA-v2 Q6 — optional leader sequence played immediately before a
    // viewer-requested song (jukebox mode). Null/empty = no leader.
    private String requestLeaderSequence;
    // PSA-v2 Q6 — optional leader sequence played immediately before a
    // vote-winner song (voting mode). Null/empty = no leader.
    private String voteLeaderSequence;
    // PSA-v2 Q7 — operator-picked next PSA, fires once at the next sequence
    // boundary (out-of-band from cadence) and then clears. Null = no override.
    private String nextPsaOverride;

    // 2FA PRD §6.2 — opt-in TOTP second factor. @Ignore keeps the whole
    // config (encrypted secret + hashed recovery codes) out of the viewer /
    // plugins-api GraphQL schemas; only control-panel exposes a derived
    // mfaEnabled boolean. BSON persistence is unaffected by @Ignore.
    @Ignore
    private MfaConfig mfa;

    // PRD-013 P0-1 — marketing/lifecycle email consent (see documents/Show).
    // @Ignore keeps consent out of the viewer / plugins-api GraphQL schemas;
    // only control-panel reads or writes it. BSON persistence unaffected.
    @Ignore
    private Boolean marketingOptIn;
    @Ignore
    private LocalDateTime optInUpdatedAt;

    @BsonIgnore
    private String serviceToken;
}
