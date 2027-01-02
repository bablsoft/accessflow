import { useEffect, useRef, useState } from 'react';
import { Button } from 'antd';
import { WarningOutlined } from '@ant-design/icons';
import { useLocation, useNavigate, useSearchParams, type Location } from 'react-router-dom';
import { useQueries, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Page } from '@/components/layout';
import { useConfirm } from '@/components/layout/useConfirm';
import { EmptyState } from '@/components/common/EmptyState';
import { RouteFallback } from '@/components/layout/RouteFallback';
import { useAuthStore } from '@/store/authStore';
import { useDocumentTitle } from '@/hooks/useDocumentTitle';
import { useGovernanceDomains } from '@/hooks/useGovernanceDomains';
import { usePresetKey } from '@/hooks/usePresetKey';
import { datasourceKeys, getDatasource, listDatasources } from '@/api/datasources';
import { getQuery, queryKeys } from '@/api/queries';
import { usePermission } from '@/utils/permissions';
import { isOwnResubmittable } from '@/utils/resubmission';
import { buildRequestAccessUrl } from '@/pages/access-requests/accessRequestPrefill';
import {
  activateTab,
  activeTab,
  addTab,
  closeStoredTab,
  closeTab,
  emptyTabsState,
  isTabBlank,
  loadEditorTabs,
  openInTab,
  renameTab,
  replaceTab,
  saveEditorTabs,
  updateTab,
  type EditorTab,
  type EditorTabContent,
} from './editorTabs';
import { EMPTY_TAB_MEMORY, type EditorTabMemory } from './editorTabMemory';
import { EditorTabPane } from './EditorTabPane';
import { EditorTabStrip } from './EditorTabStrip';
import './editor.css';

const STRIP_ID = 'editor-tabs';
const PANEL_ID = 'editor-tab-panel';

/** What a link into the editor may start it from: a dashboard suggestion, *Duplicate*, search. */
interface EditorPreset {
  presetSql?: string;
  datasourceId?: string;
}

const resubmitIdOf = (search: string) => new URLSearchParams(search).get('resubmit');

/** Whether a navigation brings a query to open: a preset, or `?resubmit=` (#1458). */
const bringsQuery = ({ state, search }: Location) => {
  const preset = state as EditorPreset | null;
  return !!preset?.presetSql || !!preset?.datasourceId || !!resubmitIdOf(search);
};

/**
 * Takes the answer to a submission on the page that is on screen now. That need not be the one that
 * sent it: the user may have left the editor and come back, or not come back.
 */
let takeSubmitted: ((tabId: string, queryId: string) => void) | null = null;

type TabsMemory = Record<string, EditorTabMemory>;

const without = (memory: TabsMemory, id: string): TabsMemory =>
  Object.fromEntries(Object.entries(memory).filter(([key]) => key !== id));

/**
 * The query editor: the open queries (#1498), what each keeps while another is on screen, and the
 * queries that arrive from elsewhere. One query is an `EditorTabPane`.
 */
export function QueryEditorPage() {
  const { t } = useTranslation();
  // Also while there is no editor to show, and so no `PageHeader`.
  useDocumentTitle(t('editor.title'));
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const confirm = useConfirm();
  const { accessRequests } = useGovernanceDomains();
  const canAddDatasource = usePermission('DATASOURCE_MANAGE');
  const userId = useAuthStore((s) => s.user?.id);

  const [tabs, setTabs] = useState(() => loadEditorTabs(userId) ?? emptyTabsState());
  const [memory, setMemory] = useState<TabsMemory>({});
  const [restoredCount, setRestoredCount] = useState(
    () => tabs.tabs.filter((tab) => !isTabBlank(tab)).length,
  );
  const active = activeTab(tabs);
  const latestTabs = useRef(tabs);
  useEffect(() => {
    latestTabs.current = tabs;
    saveEditorTabs(userId, tabs);
  }, [userId, tabs]);

  const patchMemory = (id: string, patch: Partial<EditorTabMemory>) =>
    setMemory((all) => ({ ...all, [id]: { ...(all[id] ?? EMPTY_TAB_MEMORY), ...patch } }));
  const close = (id: string) => {
    setTabs((state) => closeTab(state, id));
    setMemory((all) => without(all, id));
  };

  // --- queries that arrive from elsewhere ---
  const { key: arrivalKey } = usePresetKey(bringsQuery);
  const [handledKey, setHandledKey] = useState('blank');
  // Not once the user has followed a plain link while the query was still being read.
  const arriving = arrivalKey !== handledKey && location.key === arrivalKey;
  const resubmitId = arriving ? searchParams.get('resubmit') : null;
  const originalQuery = useQuery({
    queryKey: queryKeys.detail(resubmitId ?? ''),
    queryFn: () => getQuery(resubmitId as string),
    enabled: !!resubmitId,
    // Always read again: *Cancel and edit* arrives here with a cached copy still in review.
    staleTime: 0,
    // A request that is gone or not visible stays so; say it at once.
    retry: false,
  });
  const readingOriginal = !!resubmitId && !originalQuery.isFetchedAfterMount;
  /** Content that found neither a blank tab nor room for another one. */
  const [homeless, setHomeless] = useState<Partial<EditorTabContent> | null>(null);

  const open = (content: Partial<EditorTabContent>) => {
    const next = openInTab(tabs, content);
    if (!next) {
      setHomeless(content);
      return;
    }
    setTabs(next);
    // A blank tab may have given way to it, and with that the schedule it may have had.
    const gone = tabs.tabs.find((tab) => !next.tabs.some((kept) => kept.id === tab.id));
    if (gone) setMemory((all) => without(all, gone.id));
  };

  if (arriving && !readingOriginal) {
    setHandledKey(arrivalKey);
    if (resubmitId) {
      const original = originalQuery.isError ? undefined : originalQuery.data;
      const opened = tabs.tabs.find((tab) => tab.resubmissionOf === resubmitId);
      if (!original || !isOwnResubmittable(original, userId)) {
        patchMemory(active.id, { resubmitProblem: { error: originalQuery.error } });
      } else if (opened) {
        setTabs(activateTab(tabs, opened.id));
      } else {
        open({
          datasourceId: original.datasource.id,
          sql: original.sql_text,
          justification: original.justification ?? '',
          resubmissionOf: original.id,
        });
      }
    } else {
      const { presetSql, datasourceId } = location.state as EditorPreset;
      open({ ...(presetSql ? { sql: presetSql } : {}), ...(datasourceId ? { datasourceId } : {}) });
    }
  }

  // Taken out of the history entry, so that a reload does not open the query once more.
  useEffect(() => {
    if (location.key === handledKey) navigate('.', { replace: true, state: null });
  }, [location.key, handledKey, navigate]);

  const askedFor = useRef<Partial<EditorTabContent> | null>(null);
  useEffect(() => {
    if (!homeless || askedFor.current === homeless) return;
    askedFor.current = homeless;
    confirm({
      title: t('editor.tabs.preset_replace_title'),
      content: t('editor.tabs.preset_replace_body'),
      okText: t('editor.tabs.preset_replace_ok'),
      onOk: () => {
        const { id, datasourceId } = activeTab(latestTabs.current);
        setTabs((state) => replaceTab(state, id, { datasourceId, ...homeless }));
        setMemory((all) => without(all, id));
      },
    });
  }, [homeless, confirm, t]);

  // --- datasources ---
  const datasourcesQuery = useQuery({
    queryKey: datasourceKeys.list({ size: 100 }),
    queryFn: () => listDatasources({ size: 100 }),
  });
  const listed = datasourcesQuery.data?.content ?? [];
  // The list is one page, so a tab's datasource beyond it is read on its own.
  const unlistedIds = datasourcesQuery.isSuccess
    ? [...new Set(tabs.tabs.flatMap((tab) => tab.datasourceId ?? []))].filter(
        (id) => !listed.some((d) => d.id === id),
      )
    : [];
  const unlistedQueries = useQueries({
    queries: unlistedIds.map((id) => ({
      queryKey: datasourceKeys.detail(id),
      queryFn: () => getDatasource(id),
      // Gone or no longer accessible: a retry cannot change that.
      retry: false,
    })),
  });
  const datasources = [...listed, ...unlistedQueries.flatMap((query) => query.data ?? [])].filter(
    (d) => d.active,
  );
  // A remembered datasource that is gone (deleted, deactivated, access revoked) falls back to the
  // first one instead of leaving the editor without a target. Only on screen: the tab keeps its id.
  const datasourceOf = (tab: EditorTab) =>
    datasources.find((d) => d.id === tab.datasourceId) ?? datasources[0];
  const ds = datasourceOf(active);
  const readingDatasource = unlistedQueries.some(
    (query, i) => query.isLoading && unlistedIds[i] === active.datasourceId,
  );

  useEffect(() => {
    const take = (tabId: string, queryId: string) => {
      if (tabs.activeId === tabId) {
        // Closed in storage only: the text stays on screen until the navigation away is done.
        navigate(`/queries/${queryId}`);
      } else {
        // The user went on with another query, so they are not taken away from it.
        setTabs((state) => closeTab(state, tabId));
        setMemory((all) => without(all, tabId));
      }
    };
    takeSubmitted = take;
    return () => {
      if (takeSubmitted === take) takeSubmitted = null;
    };
  }, [tabs.activeId, navigate]);

  if (datasourcesQuery.isLoading || readingOriginal || readingDatasource) {
    return <RouteFallback />;
  }

  if (datasourcesQuery.isError) {
    // Not "you have no datasource": the list could not be read, so nothing is known about access.
    return (
      <EmptyState
        icon={<WarningOutlined />}
        title={t('datasources.list.error')}
        action={
          <Button onClick={() => void datasourcesQuery.refetch()}>{t('common.retry')}</Button>
        }
      />
    );
  }

  if (!ds) {
    return (
      <EmptyState
        title={t('editor.no_datasource_title')}
        description={
          canAddDatasource
            ? t('datasources.list.empty')
            : accessRequests
              ? t('editor.no_datasource_description')
              : t('editor.no_datasource_description_ask_admin')
        }
        action={
          canAddDatasource ? (
            <Button type="primary" onClick={() => navigate('/datasources/new')}>
              {t('datasources.list.add_button')}
            </Button>
          ) : accessRequests ? (
            <Button type="primary" onClick={() => navigate(buildRequestAccessUrl())}>
              {t('editor.request_access')}
            </Button>
          ) : undefined
        }
      />
    );
  }

  return (
    <Page>
      <EditorTabStrip
        id={STRIP_ID}
        panelId={PANEL_ID}
        tabs={tabs.tabs}
        activeId={active.id}
        datasourceName={(tab) => datasourceOf(tab)?.name}
        onActivate={(id) => setTabs((state) => activateTab(state, id))}
        onAdd={() => setTabs((state) => addTab(state, { datasourceId: ds.id }))}
        onClose={close}
        onRename={(id, title) => setTabs((state) => renameTab(state, id, title))}
      />
      <div
        role="tabpanel"
        id={PANEL_ID}
        aria-labelledby={`${STRIP_ID}-tab-${active.id}`}
        className="af-editor-pane"
      >
        <EditorTabPane
          key={active.id}
          tab={active}
          memory={memory[active.id] ?? EMPTY_TAB_MEMORY}
          ds={ds}
          datasources={datasources}
          onChange={(patch) => setTabs((state) => updateTab(state, active.id, patch))}
          onMemory={(patch) => {
            // An answer can outlive its tab.
            if (latestTabs.current.tabs.some((tab) => tab.id === active.id)) {
              patchMemory(active.id, patch);
            }
          }}
          onSubmitted={(queryId) => {
            closeStoredTab(userId, active.id);
            takeSubmitted?.(active.id, queryId);
          }}
          restoredCount={restoredCount}
          onRestoredSeen={() => setRestoredCount(0)}
        />
      </div>
    </Page>
  );
}
