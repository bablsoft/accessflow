import type { TFunction } from 'i18next';
import {
  useId,
  useRef,
  useState,
  type FocusEvent,
  type KeyboardEvent,
  type MouseEvent,
} from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Badge, Button, Dropdown, message, Popconfirm, Skeleton, Tooltip } from 'antd';
import { BellOutlined, DeleteOutlined } from '@ant-design/icons';
import {
  deleteAllNotifications,
  deleteNotification,
  fetchUnreadCount,
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  notificationKeys,
} from '@/api/notifications';
import { tourAnchor } from '@/components/tour/tourAnchor';
import { apiErrorMessage } from '@/utils/apiErrors';
import { showApiError } from '@/utils/showApiError';
import { reviewHubPath } from '@/utils/reviewHubTabs';
import { userDisplay } from '@/utils/userDisplay';
import type { UserNotification, UserNotificationPayload } from '@/types/api';
import './notification-bell.css';

const PAGE_SIZE = 20;
const MAX_BADGE = 99;

export function NotificationBell() {
  const { t, i18n } = useTranslation();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const [confirming, setConfirming] = useState(false);
  const anchorRef = useRef<HTMLDivElement>(null);
  const bellRef = useRef<HTMLButtonElement>(null);
  const deleteAllRef = useRef<HTMLButtonElement | HTMLAnchorElement>(null);
  const panelId = useId();

  const unreadQuery = useQuery({
    queryKey: notificationKeys.unreadCount(),
    queryFn: fetchUnreadCount,
    refetchInterval: 60_000,
  });

  const listQuery = useQuery({
    queryKey: notificationKeys.list({ page: 0, size: PAGE_SIZE }),
    queryFn: () => listNotifications({ page: 0, size: PAGE_SIZE }),
    enabled: open,
  });

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: notificationKeys.all });
  };

  const markRead = useMutation({
    mutationFn: (id: string) => markNotificationRead(id),
    onSuccess: invalidate,
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('notifications.error'))),
  });

  const markAll = useMutation({
    mutationFn: () => markAllNotificationsRead(),
    onSuccess: invalidate,
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('notifications.error'))),
  });

  const remove = useMutation({
    mutationFn: (id: string) => deleteNotification(id),
    onSuccess: invalidate,
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('notifications.error'))),
  });

  const removeAll = useMutation({
    mutationFn: () => deleteAllNotifications(),
    onSuccess: invalidate,
    onError: (err) => showApiError(message, err, (e) => apiErrorMessage(e, () => t('notifications.error'))),
  });

  // A control that goes away when it is used hands its focus on first: left on it, the focus
  // falls to the page, out of the panel. The bell takes it from an opened row, from "Mark all as
  // read" and from a confirmed "Delete all".
  const focusBell = () => bellRef.current?.focus();

  // The delete-all confirmation lives in the panel and closes with it.
  const closePanel = () => {
    setOpen(false);
    setConfirming(false);
  };

  // Every row is a button, with or without a target: activating it always marks it read and
  // closes the panel, and navigates only when the event has a page to open.
  const onRowClick = (item: UserNotification) => {
    if (!item.read) {
      markRead.mutate(item.id);
    }
    closePanel();
    focusBell();
    const target = routeForNotification(item);
    if (target) {
      navigate(target);
    }
  };

  // The delete button is disabled while the request runs and then goes with its row, so its
  // focus moves to the row that takes that place, or to the bell after the last one.
  const onDeleteClick = (e: MouseEvent<HTMLElement>, id: string) => {
    const row = e.currentTarget.closest('li');
    const neighbour = row?.nextElementSibling ?? row?.previousElementSibling;
    const next = neighbour?.querySelector<HTMLElement>('.af-notif-row-main') ?? bellRef.current;
    next?.focus();
    remove.mutate(id);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === 'Tab') {
      // Dropdown is built for menus: its window-level key handler reads Tab as leaving one. It
      // moves the focus onto the popup once, then closes it and refocuses the trigger, which puts
      // every control in this panel out of reach. The panel is a list of buttons, not a menu, so
      // Tab is kept from that handler and left to the browser.
      e.stopPropagation();
    } else if (e.key === 'Enter' && e.repeat) {
      // A held Enter repeats, and the repeat would press whatever the first press moved the focus
      // to: the next row after a delete, the bell after a row is opened.
      e.preventDefault();
    }
  };

  // Tabbing past either end of the panel leaves it; left open it would cover the page.
  const closeWhenFocusLeaves = (e: FocusEvent<HTMLDivElement>) => {
    const next = e.relatedTarget;
    if (next && !e.currentTarget.contains(next)) {
      closePanel();
    }
  };

  // Escape, the bell and a click elsewhere all close through here. Escape leaves the focus on a
  // control that is about to be hidden, so it is returned to the bell.
  const onOpenChange = (next: boolean) => {
    if (next) {
      setOpen(true);
      return;
    }
    if (anchorRef.current?.contains(document.activeElement)) {
      focusBell();
    }
    closePanel();
  };

  const unreadCount = unreadQuery.data?.count ?? 0;
  const items = listQuery.data?.content ?? [];

  const dropdown = (
    // Focusable, but not a tab stop of its own (Firefox makes every scrolling box one): a click
    // on its text then keeps the focus inside the panel, where the next Tab finds a control.
    <div id={panelId} className="af-notif-panel" tabIndex={-1}>
      <div className="af-notif-header">
        <span className="af-notif-title">{t('notifications.title')}</span>
        <div className="af-notif-actions">
          {unreadCount > 0 && (
            <Button
              type="link"
              size="small"
              onClick={() => {
                focusBell();
                markAll.mutate();
              }}
              disabled={markAll.isPending}
            >
              {t('notifications.mark_all_read')}
            </Button>
          )}
          {items.length > 0 && (
            <Popconfirm
              title={t('notifications.delete_all_confirm')}
              okText={t('notifications.delete_all')}
              okButtonProps={{ danger: true, loading: removeAll.isPending }}
              cancelText={t('common.cancel')}
              open={confirming}
              onOpenChange={setConfirming}
              onConfirm={() => {
                focusBell();
                removeAll.mutate();
              }}
              // Cancel is hidden with the confirmation: its focus goes back to the button that
              // opened it.
              onCancel={() => deleteAllRef.current?.focus()}
              // Next to its trigger, so Tab reaches the confirmation before the rows.
              getPopupContainer={(trigger) => trigger.parentElement ?? document.body}
              // Hidden at once when it closes: its buttons are no Tab stops while it fades out.
              styles={{ root: confirming ? {} : { visibility: 'hidden' } }}
            >
              <Button
                ref={deleteAllRef}
                type="link"
                size="small"
                danger
                disabled={removeAll.isPending}
              >
                {t('notifications.delete_all')}
              </Button>
            </Popconfirm>
          )}
        </div>
      </div>
      {listQuery.isLoading && open ? (
        <div className="u-p-3">
          <Skeleton active paragraph={{ rows: 3 }} />
        </div>
      ) : items.length === 0 ? (
        <div className="af-notif-empty">{t('notifications.empty')}</div>
      ) : (
        // An explicit role: Safari drops list semantics from a list styled without markers.
        <ul className="af-notif-list" role="list">
          {items.map((item) => (
            <li key={item.id} className={item.read ? 'af-notif-row read' : 'af-notif-row unread'}>
              <button
                type="button"
                className="af-notif-row-main"
                onClick={() => onRowClick(item)}
              >
                {!item.read && (
                  <>
                    <span className="af-notif-dot" aria-hidden />
                    <span className="af-notif-sr-only">{t('notifications.unread')}</span>
                  </>
                )}
                <span className="af-notif-row-text">
                  <span className="af-notif-message">
                    {renderMessage(item, t, i18n.language)}
                  </span>
                  <span className="af-notif-time">
                    {formatRelative(item.created_at, i18n.language)}
                  </span>
                </span>
              </button>
              <Tooltip title={t('notifications.delete')}>
                <Button
                  className="af-notif-delete"
                  type="text"
                  size="small"
                  aria-label={t('notifications.delete')}
                  icon={<DeleteOutlined />}
                  onClick={(e) => onDeleteClick(e, item.id)}
                  disabled={remove.isPending}
                />
              </Tooltip>
            </li>
          ))}
        </ul>
      )}
    </div>
  );

  return (
    <div
      {...tourAnchor('topbar-notifications')}
      ref={anchorRef}
      className="af-notif-anchor"
      onKeyDown={onKeyDown}
      onBlur={closeWhenFocusLeaves}
    >
      <Dropdown
        open={open}
        onOpenChange={onOpenChange}
        trigger={['click']}
        placement="bottomRight"
        popupRender={() => dropdown}
        // Right after the bell in the document, where Tab and a screen reader look next.
        getPopupContainer={() => anchorRef.current ?? document.body}
        // Hidden at once when it closes: its controls are no Tab stops while it fades out. Set
        // on the popup itself, because Ant Design does not re-render a closed popup's content.
        styles={{ root: open ? {} : { visibility: 'hidden' } }}
      >
        <button
          ref={bellRef}
          type="button"
          className="af-icon-btn"
          aria-label={
            unreadCount > 0
              ? t('notifications.title_unread', {
                  unread: unreadCount > MAX_BADGE ? `${MAX_BADGE}+` : unreadCount,
                })
              : t('notifications.title')
          }
          aria-expanded={open}
          aria-controls={open ? panelId : undefined}
        >
          <Badge count={unreadCount} size="small" overflowCount={MAX_BADGE}>
            <BellOutlined />
          </Badge>
        </button>
      </Dropdown>
    </div>
  );
}

function renderMessage(
  item: UserNotification,
  t: TFunction,
  locale: string,
): string {
  const payload: UserNotificationPayload = item.payload ?? {};
  const datasource = payload.datasource ?? '—';
  // Access (JIT) events may target an API connector instead of a datasource; the
  // interpolation variable name stays `datasource` so existing locale strings keep working.
  const accessResource = payload.connector ?? payload.datasource ?? '—';
  switch (item.event_type) {
    case 'QUERY_SUBMITTED':
      return payload.submitter
        ? t('notifications.events.QUERY_SUBMITTED', {
            submitter: payload.submitter_name ?? payload.submitter,
            datasource,
          })
        : t('notifications.events.QUERY_SUBMITTED_no_submitter', { datasource });
    case 'QUERY_APPROVED':
      return t('notifications.events.QUERY_APPROVED', { datasource });
    case 'QUERY_REJECTED':
      return t('notifications.events.QUERY_REJECTED', { datasource });
    case 'QUERY_ESCALATED':
      return t('notifications.events.QUERY_ESCALATED', { datasource });
    case 'QUERY_EXECUTED':
      return t('notifications.events.QUERY_EXECUTED', { datasource });
    case 'REVIEW_TIMEOUT':
      return t('notifications.events.REVIEW_TIMEOUT', { datasource });
    // #622 — without these cases the bell renders a contentless "New notification", since the
    // backend records an in-app row for every event regardless of what the UI knows about.
    case 'REVIEW_ESCALATED':
      return t('notifications.events.REVIEW_ESCALATED', { datasource });
    case 'REVIEW_NUDGE':
      // #985 — a deployment nudge carries the pipeline name in the `datasource` payload field.
      return item.deployment_request_id
        ? t('notifications.events.REVIEW_NUDGE_deployment', { pipeline: datasource })
        : t('notifications.events.REVIEW_NUDGE', { datasource });
    // #1365 — an earlier stage approved; the recipient's stage is now the one being waited on.
    case 'REVIEW_STAGE_ADVANCED':
      return t('notifications.events.REVIEW_STAGE_ADVANCED', { datasource });
    case 'AI_HIGH_RISK':
      return t('notifications.events.AI_HIGH_RISK', { datasource });
    case 'API_REQUEST_SUBMITTED':
      return payload.submitter
        ? t('notifications.events.API_REQUEST_SUBMITTED', {
            submitter: payload.submitter_name ?? payload.submitter,
            datasource,
          })
        : t('notifications.events.API_REQUEST_SUBMITTED_no_submitter', { datasource });
    case 'API_REQUEST_APPROVED':
      return t('notifications.events.API_REQUEST_APPROVED', { datasource });
    case 'API_REQUEST_EXECUTED':
      return t('notifications.events.API_REQUEST_EXECUTED', { datasource });
    case 'API_REQUEST_FAILED':
      return t('notifications.events.API_REQUEST_FAILED', { datasource });
    case 'ACCESS_REQUEST_SUBMITTED':
      return payload.requester
        ? t('notifications.events.ACCESS_REQUEST_SUBMITTED', {
            requester: payload.requester,
            datasource: accessResource,
          })
        : t('notifications.events.ACCESS_REQUEST_SUBMITTED_no_requester', {
            datasource: accessResource,
          });
    case 'ACCESS_REQUEST_APPROVED':
      return t('notifications.events.ACCESS_REQUEST_APPROVED', { datasource: accessResource });
    case 'ACCESS_REQUEST_REJECTED':
      return t('notifications.events.ACCESS_REQUEST_REJECTED', { datasource: accessResource });
    case 'ACCESS_GRANT_EXPIRED':
      return t('notifications.events.ACCESS_GRANT_EXPIRED', { datasource: accessResource });
    case 'ACCESS_GRANT_REVOKED':
      return t('notifications.events.ACCESS_GRANT_REVOKED', { datasource: accessResource });
    // AF-383 — the flagged user rides in `submitter` / `submitter_name`, and is named the way the
    // anomalies page this row opens names them: display name, else email.
    case 'ANOMALY_DETECTED': {
      const user = userDisplay(payload.submitter_name, payload.submitter);
      return user
        ? t('notifications.events.ANOMALY_DETECTED', { user, datasource })
        : t('notifications.events.ANOMALY_DETECTED_no_user', { datasource });
    }
    // AF-385 — whoever took the emergency path rides in `submitter` / `submitter_name`, and is
    // named the way the break-glass log this row opens names them: display name, else email.
    case 'BREAK_GLASS_EXECUTED': {
      const submitter = userDisplay(payload.submitter_name, payload.submitter);
      return submitter
        ? t('notifications.events.BREAK_GLASS_EXECUTED', { submitter, datasource })
        : t('notifications.events.BREAK_GLASS_EXECUTED_no_submitter', { datasource });
    }
    // AF-498 — the digest is the recipient's own numbers. A row recorded before the payload
    // carried them has only the sentence.
    case 'WEEKLY_DIGEST': {
      const counts = digestCounts(payload);
      return counts
        ? t('notifications.events.WEEKLY_DIGEST', counts)
        : t('notifications.events.WEEKLY_DIGEST_no_counts');
    }
    // AF-384 — a campaign row has no target id: its name and deadline ride in the payload, and a
    // row recorded before they did names no campaign.
    case 'ATTESTATION_CAMPAIGN_OPENED': {
      const campaign = payload.campaign?.trim();
      if (!campaign) {
        return t('notifications.events.ATTESTATION_CAMPAIGN_OPENED_no_campaign');
      }
      const due = formatDeadline(payload.due_at, locale);
      return due
        ? t('notifications.events.ATTESTATION_CAMPAIGN_OPENED', { campaign, due })
        : t('notifications.events.ATTESTATION_CAMPAIGN_OPENED_no_due', { campaign });
    }
    // AF-499 — sent to the request's submitter alone. A row that names no datasource gets the
    // shorter sentence.
    case 'ERASURE_APPROVED': {
      const name = payload.datasource?.trim();
      return name
        ? t('notifications.events.ERASURE_APPROVED', { datasource: name })
        : t('notifications.events.ERASURE_APPROVED_no_datasource');
    }
    // #625 — the resource name rides in the `datasource` payload field for both grant kinds.
    case 'GRANT_STALE':
      return t('notifications.events.GRANT_STALE', { datasource: accessResource });
    // #626 — the exporter rides in `submitter`, the classification list in
    // `export_classifications`.
    case 'SENSITIVE_RESULT_EXPORTED':
      return t('notifications.events.SENSITIVE_RESULT_EXPORTED', {
        datasource: accessResource,
        classifications: payload.export_classifications ?? '—',
      });
    // #695 — the pipeline name rides in the `datasource` payload field.
    case 'DEPLOYMENT_SUBMITTED':
      return payload.submitter
        ? t('notifications.events.DEPLOYMENT_SUBMITTED', {
            submitter: payload.submitter_name ?? payload.submitter,
            pipeline: datasource,
            environment: payload.environment ?? '—',
            version: payload.version ?? '—',
          })
        : t('notifications.events.DEPLOYMENT_SUBMITTED_no_submitter', { pipeline: datasource });
    case 'DEPLOYMENT_APPROVED':
      return t('notifications.events.DEPLOYMENT_APPROVED', {
        environment: payload.environment ?? '—',
        version: payload.version ?? '—',
      });
    case 'DEPLOYMENT_REJECTED':
      return t('notifications.events.DEPLOYMENT_REJECTED', {
        environment: payload.environment ?? '—',
        version: payload.version ?? '—',
      });
    case 'DEPLOYMENT_OUTCOME_FAILED':
      return t('notifications.events.DEPLOYMENT_OUTCOME_FAILED', {
        pipeline: datasource,
        // Translated via enums.deployment_outcome — never the raw backend enum name.
        outcome: payload.outcome ? t(`enums.deployment_outcome.${payload.outcome}`) : '—',
      });
    // #1026 — a recommendation: the release is still running, nothing was rolled back.
    case 'DEPLOYMENT_VERIFICATION_FAILED':
      return t('notifications.events.DEPLOYMENT_VERIFICATION_FAILED', {
        pipeline: datasource,
        environment: payload.environment ?? '—',
        version: payload.version ?? '—',
        detail: payload.verification_detail ?? '—',
      });
    case 'DEPLOYMENT_BREAK_GLASS_EXECUTED':
      return payload.submitter
        ? t('notifications.events.DEPLOYMENT_BREAK_GLASS_EXECUTED', {
            submitter: payload.submitter_name ?? payload.submitter,
            pipeline: datasource,
          })
        : t('notifications.events.DEPLOYMENT_BREAK_GLASS_EXECUTED_no_submitter', {
            pipeline: datasource,
          });
    // #882 — the pipeline rides in `datasource`, the change set in `change_set`.
    case 'SCHEMA_CHANGE_PROMOTION_SUBMITTED':
      return t('notifications.events.SCHEMA_CHANGE_PROMOTION_SUBMITTED', {
        changeSet: payload.change_set ?? '—',
        environment: payload.environment ?? '—',
      });
    case 'SCHEMA_CHANGE_PROMOTION_APPLIED':
      return t('notifications.events.SCHEMA_CHANGE_PROMOTION_APPLIED', {
        changeSet: payload.change_set ?? '—',
        environment: payload.environment ?? '—',
      });
    // A partial run is its own message: some statements ran and nothing rolls them back.
    case 'SCHEMA_CHANGE_PROMOTION_FAILED':
      return t(
        payload.promotion_status === 'PARTIALLY_APPLIED'
          ? 'notifications.events.SCHEMA_CHANGE_PROMOTION_FAILED_partial'
          : 'notifications.events.SCHEMA_CHANGE_PROMOTION_FAILED',
        { changeSet: payload.change_set ?? '—', environment: payload.environment ?? '—' },
      );
    case 'SCHEMA_DRIFT_DETECTED':
      return t('notifications.events.SCHEMA_DRIFT_DETECTED', {
        count: payload.new_finding_count ?? 0,
        pipeline: datasource,
        environment: payload.environment ?? '—',
      });
    // #942 — the budget's user rides in `submitter` (the admin copy of an exhaustion names them).
    case 'DATA_BUDGET_THRESHOLD_REACHED':
      return t('notifications.events.DATA_BUDGET_THRESHOLD_REACHED', {
        percent: payload.used_percent ?? '—',
        budget: payload.budget ?? '—',
        datasource,
      });
    case 'DATA_BUDGET_EXHAUSTED':
      return t('notifications.events.DATA_BUDGET_EXHAUSTED', {
        budget: payload.budget ?? '—',
        user: payload.submitter_name ?? payload.submitter ?? '—',
        datasource,
      });
    // #895 — connector-scoped API events; the connector name rides in `datasource`.
    case 'API_CONNECTOR_OAUTH2_TOKEN_FAILED':
      return t('notifications.events.API_CONNECTOR_OAUTH2_TOKEN_FAILED', { connector: datasource });
    case 'API_CONNECTOR_DRIFT':
      // #1329: the added read operations are already in the catalog — nothing to review.
      if (payload.auto_accepted === true) {
        return t('notifications.events.API_CONNECTOR_DRIFT_AUTO_ACCEPTED', { connector: datasource });
      }
      return t('notifications.events.API_CONNECTOR_DRIFT', {
        count: Number(payload.detail ?? 0) || 0,
        connector: datasource,
      });
    case 'API_CONNECTOR_UNHEALTHY':
      return t('notifications.events.API_CONNECTOR_UNHEALTHY', { connector: datasource });
    // #973 — `detail` is "<spend> / <budget>" in the connector's accounting unit.
    case 'API_CONNECTOR_BUDGET_EXCEEDED':
      return t('notifications.events.API_CONNECTOR_BUDGET_EXCEEDED', {
        connector: datasource,
        detail: payload.detail ?? '—',
      });
    // #1019 — `detail` is the UTC date the connector's secrets were last rotated.
    case 'API_CONNECTOR_SECRET_STALE':
      return t('notifications.events.API_CONNECTOR_SECRET_STALE', {
        connector: datasource,
        date: payload.detail ?? '—',
      });
    default:
      return t('notifications.events.fallback');
  }
}

export function routeForNotification(item: UserNotification): string | null {
  // #622 escalations and nudges are the only event types raised for BOTH queries and API
  // requests, so unlike every branch below them the event name alone does not say which queue the
  // recipient needs — `api_request_id` does. Without this check a stalled API request would send
  // the reviewer to the SQL queue, where it does not appear. Deployment reviews (#985) reuse the
  // same two types and carry `deployment_request_id`.
  if (item.event_type === 'REVIEW_ESCALATED' || item.event_type === 'REVIEW_NUDGE') {
    if (item.deployment_request_id) {
      return reviewHubPath('deployments');
    }
    return item.api_request_id ? reviewHubPath('api') : reviewHubPath('queries');
  }
  // Reviewer-targeted: lands on the review queue, not the submitter-only detail page.
  if (item.event_type === 'QUERY_SUBMITTED' || item.event_type === 'REVIEW_STAGE_ADVANCED') {
    return reviewHubPath('queries');
  }
  if (item.event_type === 'API_REQUEST_SUBMITTED') {
    return reviewHubPath('api');
  }
  if (item.event_type === 'ACCESS_REQUEST_SUBMITTED') {
    return '/admin/access-requests';
  }
  // Terminal access events are requester-targeted → the requester's own access page.
  if (
    item.event_type === 'ACCESS_REQUEST_APPROVED' ||
    item.event_type === 'ACCESS_REQUEST_REJECTED' ||
    item.event_type === 'ACCESS_GRANT_EXPIRED' ||
    item.event_type === 'ACCESS_GRANT_REVOKED'
  ) {
    return '/access-requests';
  }
  // Admin-targeted: the report is where the grant can actually be acted on, and it is where the
  // same event's email points.
  if (item.event_type === 'GRANT_STALE') {
    return '/admin/over-provisioned-access';
  }
  // Admin-targeted (AF-383): the row names no single anomaly, so it opens the list, where the
  // same event's email points too.
  if (item.event_type === 'ANOMALY_DETECTED') {
    return '/admin/anomalies';
  }
  // Admin-targeted (AF-385): the mandatory retro-review is acknowledged on the break-glass log,
  // which shows the statement and links on to the query. The query page has no way back to it.
  if (item.event_type === 'BREAK_GLASS_EXECUTED') {
    return '/admin/break-glass';
  }
  // AF-498 — where the digest's own email points.
  if (item.event_type === 'WEEKLY_DIGEST') {
    return '/dashboard';
  }
  // AF-384 — the worklist is where a campaign's grants are certified or revoked, and where the
  // same event's email points. It has no per-campaign view to open instead.
  if (item.event_type === 'ATTESTATION_CAMPAIGN_OPENED') {
    return '/reviews/attestations';
  }
  // AF-499 — submitter-targeted: the page lists the caller's own erasure requests with their
  // status, below its form and behind no permission. It has no per-request view to open instead.
  if (item.event_type === 'ERASURE_APPROVED') {
    return '/lifecycle/erasure';
  }
  // Terminal API events are submitter-targeted → the API-request detail page.
  if (
    item.event_type === 'API_REQUEST_APPROVED' ||
    item.event_type === 'API_REQUEST_EXECUTED' ||
    item.event_type === 'API_REQUEST_FAILED'
  ) {
    return item.api_request_id ? `/api-requests/${item.api_request_id}` : null;
  }
  // Deployment events (#695/#696): submission goes to the Deployments tab of the unified review
  // queue (#772), an outcome failure to its Rollbacks tab, and the submitter/admin-targeted events
  // to the deployment detail.
  if (item.event_type === 'DEPLOYMENT_SUBMITTED') {
    return reviewHubPath('deployments');
  }
  // Only a ROLLED_BACK outcome opens a rollback review; a plain FAILED one never appears on
  // that worklist, so send those to the deployment itself.
  if (item.event_type === 'DEPLOYMENT_OUTCOME_FAILED') {
    if (item.payload.outcome === 'ROLLED_BACK') return reviewHubPath('rollbacks');
    return item.deployment_request_id ? `/deployments/${item.deployment_request_id}` : '/deployments';
  }
  if (
    item.event_type === 'DEPLOYMENT_APPROVED' ||
    item.event_type === 'DEPLOYMENT_REJECTED' ||
    item.event_type === 'DEPLOYMENT_BREAK_GLASS_EXECUTED' ||
    // #1026: always the deployment itself — nothing was rolled back, so no rollback review.
    item.event_type === 'DEPLOYMENT_VERIFICATION_FAILED'
  ) {
    return item.deployment_request_id ? `/deployments/${item.deployment_request_id}` : '/deployments';
  }
  // Schema-change promotions (#882) are reviewed and run as request groups, so the reviewer lands
  // on the group review queue and the promoter on their own groups. Drift lands on its page (#883).
  if (item.event_type === 'SCHEMA_CHANGE_PROMOTION_SUBMITTED') {
    return '/request-groups/reviews';
  }
  if (
    item.event_type === 'SCHEMA_CHANGE_PROMOTION_APPLIED' ||
    item.event_type === 'SCHEMA_CHANGE_PROMOTION_FAILED'
  ) {
    return '/request-groups';
  }
  if (item.event_type === 'SCHEMA_DRIFT_DETECTED') {
    return '/schema-drift';
  }
  // #942: a data budget constrains reads, so the recipient lands where reads are written. The
  // editor takes its datasource from router state, not the URL, so the route carries no id.
  if (
    item.event_type === 'DATA_BUDGET_THRESHOLD_REACHED' ||
    item.event_type === 'DATA_BUDGET_EXHAUSTED'
  ) {
    return '/editor';
  }
  // #895: connector events land on the connector's settings page; drift opens its drift tab.
  if (
    item.event_type === 'API_CONNECTOR_OAUTH2_TOKEN_FAILED' ||
    item.event_type === 'API_CONNECTOR_DRIFT' ||
    item.event_type === 'API_CONNECTOR_UNHEALTHY' ||
    item.event_type === 'API_CONNECTOR_BUDGET_EXCEEDED' ||
    item.event_type === 'API_CONNECTOR_SECRET_STALE'
  ) {
    const connectorId = item.payload.connector_id;
    if (!connectorId) return '/api-connectors';
    const settings = `/api-connectors/${connectorId}/settings`;
    return item.event_type === 'API_CONNECTOR_DRIFT' ? `${settings}?tab=drift` : settings;
  }
  return item.query_request_id ? `/queries/${item.query_request_id}` : null;
}

/** The digest's four counts as interpolation values, or null unless the row carries them all. */
function digestCounts(payload: UserNotificationPayload) {
  const {
    total_queries: totalQueries,
    pending_approvals: pendingApprovals,
    open_anomalies: openAnomalies,
    open_suggestions: openSuggestions,
  } = payload;
  if (
    typeof totalQueries !== 'number' ||
    typeof pendingApprovals !== 'number' ||
    typeof openAnomalies !== 'number' ||
    typeof openSuggestions !== 'number'
  ) {
    return null;
  }
  return { totalQueries, pendingApprovals, openAnomalies, openSuggestions };
}

/**
 * A deadline in the reader's language and time zone, or null when `iso` is unusable. The time of
 * day is part of it: a campaign closes at that instant and settles whatever is still undecided.
 */
function formatDeadline(iso: string | undefined, locale: string): string | null {
  if (!iso) return null;
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return null;
  return new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(date);
}

function formatRelative(iso: string, locale: string): string {
  const then = new Date(iso).getTime();
  if (Number.isNaN(then)) return iso;
  const deltaSec = Math.round((then - Date.now()) / 1000);
  const abs = Math.abs(deltaSec);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  if (abs < 60) return rtf.format(deltaSec, 'second');
  if (abs < 3600) return rtf.format(Math.round(deltaSec / 60), 'minute');
  if (abs < 86400) return rtf.format(Math.round(deltaSec / 3600), 'hour');
  return rtf.format(Math.round(deltaSec / 86400), 'day');
}
