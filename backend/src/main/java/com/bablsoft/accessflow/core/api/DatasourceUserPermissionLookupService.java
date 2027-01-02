package com.bablsoft.accessflow.core.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DatasourceUserPermissionLookupService {

    /**
     * The user's <b>effective</b> permission on a datasource — the most-permissive union of their
     * direct grant (if any) and every unexpired group grant for a group they belong to (AF-530).
     * Boolean flags are OR-ed; allow-lists (allowed schemas/tables) merge to their union (any
     * contributor with no restriction ⇒ all allowed); the restricted-columns mask merges to the
     * intersection (a column is masked only when every contributor masks it). Two kinds of field
     * deliberately merge the other way: the row-limit override merges to the <b>smallest</b>
     * non-null value (most restrictive), so a wide group grant can never raise a tight per-user
     * cap, and is {@code null} only when no contributor sets one (#933); the deny-lists — denied
     * schemas and tables (#939), columns (#1099) and query shapes (#940) — merge to their
     * <b>union</b>, so no contributor can lift another's denial. Expired grants contribute nothing;
     * returns empty when no unexpired grant applies.
     */
    Optional<DatasourceUserPermissionView> findFor(UUID userId, UUID datasourceId);

    /**
     * The merge {@link #findFor} applies, over a list the caller already holds (AF-859).
     *
     * <p>Pure — no I/O. The reverse index reads every contribution on a datasource in three queries
     * and then has to merge each user's own set; without this it would either issue a
     * {@code findFor} per candidate or re-implement the merge, and a second implementation of these
     * rules would eventually disagree with the one that authorizes queries.
     *
     * @return empty when {@code contributions} is empty
     */
    Optional<DatasourceUserPermissionView> mergeContributions(
            List<DatasourcePermissionContribution> contributions);

    /**
     * The user's <b>direct</b> per-user grant on a datasource, ignoring group grants and expiry.
     * Used by JIT-access materialisation, which manages the per-user
     * {@code datasource_user_permissions} row specifically and must not act on a group grant.
     */
    Optional<DatasourceUserPermissionView> findDirectFor(UUID userId, UUID datasourceId);

    /**
     * Only which row {@link #findDirectFor} would return, and when it ends. Ending an access request
     * asks this to report what the user keeps, which has to work from any network, so unlike the
     * other lookups it is not limited by network zones.
     */
    Optional<DirectPermissionRef> findDirectRefFor(UUID userId, UUID datasourceId);

    /** {@code expiresAt} is {@code null} for a permission that does not end. */
    record DirectPermissionRef(UUID id, Instant expiresAt) {
    }

    /**
     * The unexpired grants that <em>feed</em> {@link #findFor}, before they are merged (AF-859).
     *
     * <p>{@code findFor} merges over exactly this list, so a caller that needs to name the
     * contributing grants gets the real inputs rather than a second derivation that could disagree
     * with the one enforcement uses. Empty when no unexpired grant applies.
     */
    List<DatasourcePermissionContribution> findContributions(UUID userId, UUID datasourceId);

    /**
     * Every unexpired contribution of one user, across datasources (#1448) — their direct rows plus
     * every row of each group they belong to, in a fixed number of queries.
     *
     * <p>Input of the self-service access view ("what can I use"). Not merged: group by datasource
     * and pass each set to {@link #mergeContributions}. Datasource liveness and organization are not
     * checked here — the caller decides what an inactive datasource means for its question.
     */
    List<DatasourcePermissionContribution> findContributionsForUser(UUID userId);

    /**
     * Every unexpired contribution on a datasource, for every user who has one (AF-859) — the
     * direct rows plus each group row expanded across that group's members.
     *
     * <p>Backs the reverse index ("who can reach this table"). Deliberately not paginated: the
     * merge that decides whether a user is actually granted runs in Java over a user's whole set of
     * contributions, so a caller must see all of them before it can filter or slice.
     */
    List<DatasourcePermissionContribution> findContributionsForDatasource(UUID datasourceId);

    /**
     * Every unexpired {@code can_break_glass} contribution in an organization, for every user who
     * holds one (#968) — the direct rows plus each group row expanded across that group's members.
     *
     * <p>Backs the privileged-access report ("who can reach data without a grant"). Deliberately
     * not paginated and deliberately not merged: the report is one row per identity and names each
     * contributing grant with its own expiry, so it needs the inputs, not the effective view.
     * Datasource liveness is not checked here — the caller decides what an inactive datasource
     * means for its question.
     */
    List<DatasourcePermissionContribution> findBreakGlassContributionsForOrganization(UUID organizationId);

    /**
     * The user's currently-effective break-glass grants — permissions with {@code can_break_glass}
     * set whose {@code expires_at} is null or in the future. Backs the break-glass eligibility check
     * (AF-385).
     */
    List<DatasourceUserPermissionView> findBreakGlassEligible(UUID userId);
}
