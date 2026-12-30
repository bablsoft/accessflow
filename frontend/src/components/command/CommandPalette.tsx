import { useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { Command } from 'cmdk';
import { useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  BulbOutlined,
  EditOutlined,
  InboxOutlined,
  LoadingOutlined,
  UserOutlined,
} from '@ant-design/icons';
import type { AuthUser } from '@/api/auth';
import { listQueries, queryKeys } from '@/api/queries';
import { buildNavGroups, settingsNavItem } from '@/components/common/Sidebar';
import {
  flattenNav,
  hubGroups,
  visibleNavGroups,
  type NavEntry,
} from '@/components/common/navModel';
import { LoadTemplateModal } from '@/components/editor/LoadTemplateModal';
import { usePreferencesStore } from '@/store/preferencesStore';
import { useSwitchedOffSurfaceWork } from '@/hooks/useSwitchedOffSurfaceWork';
import type { QueryTemplate } from '@/types/api';
import { extractPlaceholders } from '@/utils/sqlPlaceholders';
import { EntityResults, QueryRow } from './EntityResults';
import { paletteFilter } from './paletteFilter';
import { ResultTracker } from './ResultTracker';
import { MAX_SEARCH_LENGTH, MIN_SEARCH_LENGTH, useEntitySearch } from './useEntitySearch';
import './command-palette.css';

const RECENT_QUERIES = { page: 0, size: 5 } as const;

interface CommandPaletteProps {
  open: boolean;
  onClose: () => void;
  user: AuthUser;
}

/** The keys cmdk moves the selection with; Ctrl goes with N, P, J and K. */
const movesSelection = (event: KeyboardEvent) =>
  ['ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key) ||
  (event.ctrlKey && ['n', 'p', 'j', 'k'].includes(event.key));

const trail = (entry: NavEntry) => [entry.groupLabel, entry.subLabel].filter(Boolean).join(' › ');

/**
 * Search-and-jump over every destination the user can see, the entities their list pages would show,
 * and a few actions. Found entities live in the query cache only: nothing of them is stored.
 */
export function CommandPalette({ open, onClose, user }: CommandPaletteProps) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const recentIds = usePreferencesStore((s) => s.navRecent);
  const theme = usePreferencesStore((s) => s.theme);
  const setTheme = usePreferencesStore((s) => s.setTheme);

  const switchedOffWork = useSwitchedOffSurfaceWork(user);
  const visibleGroups = useMemo(
    () => visibleNavGroups(buildNavGroups(t), user, switchedOffWork),
    [t, user, switchedOffWork],
  );
  const entries = useMemo(() => flattenNav(visibleGroups), [visibleGroups]);
  const recent = recentIds
    .map((id) => entries.find((e) => e.item.id === id))
    .filter((e): e is NavEntry => e !== undefined);

  const inNav = (navId: string) => entries.some((e) => e.item.id === navId);

  const [text, setText] = useState('');
  // The palette stays mounted while closed; it opens blank.
  if (!open && text !== '') setText('');
  const [selected, setSelected] = useState('');
  const listRef = useRef<HTMLDivElement>(null);
  const movedRef = useRef(false);
  const typed = text.trim();
  const search = useEntitySearch(text, open, entries);
  const found = Object.values(search.groups).some((rows) => rows.length > 0);
  const tooShort = typed.length > 0 && typed.length < MIN_SEARCH_LENGTH;
  const searching = search.isFetching && !found;

  // A template with placeholders asks for their values first, as the editor's own drawer does.
  const [template, setTemplate] = useState<QueryTemplate | null>(null);

  const { data: queries } = useQuery({
    queryKey: queryKeys.list(RECENT_QUERIES),
    queryFn: () => listQueries(RECENT_QUERIES),
    enabled: open && inNav('queries'),
  });

  const run = (action: () => void) => {
    onClose();
    action();
  };

  const go = (to: string, state?: Record<string, unknown>) =>
    run(() => navigate(to, state ? { state } : undefined));
  const openTemplate = (from: QueryTemplate, sql: string) =>
    navigate('/editor', {
      state: { presetSql: sql, datasourceId: from.datasource_id ?? undefined },
    });

  const page = (entry: NavEntry, prefix: string) => (
    <Command.Item
      key={`${prefix}-${entry.item.id}`}
      value={`${prefix} ${entry.item.label} ${trail(entry)}`}
      onSelect={() => run(() => navigate(entry.item.to))}
    >
      <span className="af-cmd-icon" aria-hidden>{entry.item.icon}</span>
      <span className="af-cmd-label">{entry.item.label}</span>
      <span className="af-cmd-hint" title={trail(entry)}>{trail(entry)}</span>
    </Command.Item>
  );

  return (
    <>
      <Command.Dialog
        open={open}
        onOpenChange={(next) => { if (!next) onClose(); }}
        label={t('command.label')}
        overlayClassName="af-cmd-overlay"
        contentClassName="af-cmd-dialog"
        filter={paletteFilter}
        value={selected}
        onValueChange={setSelected}
        onKeyDownCapture={(event) => {
          if (movesSelection(event)) movedRef.current = true;
        }}
      >
        <Command.Input
          placeholder={t('command.placeholder')}
          maxLength={MAX_SEARCH_LENGTH}
          value={text}
          onValueChange={(next) => {
            movedRef.current = false;
            setText(next);
          }}
        />
        <Command.List ref={listRef} onPointerMoveCapture={() => { movedRef.current = true; }}>
          {!tooShort && !searching && <Command.Empty>{t('command.empty')}</Command.Empty>}
          {recent.length > 0 && (
            <Command.Group heading={t('command.group_recent')}>
              {recent.map((e) => page(e, 'recent'))}
            </Command.Group>
          )}
          <Command.Group heading={t('command.group_actions')}>
            {inNav('editor') && (
              <Command.Item onSelect={() => go('/editor')}>
                <span className="af-cmd-icon" aria-hidden><EditOutlined /></span>
                <span className="af-cmd-label">{t('command.action_new_query')}</span>
              </Command.Item>
            )}
            {inNav('reviews') && (
              <Command.Item onSelect={() => go('/reviews')}>
                <span className="af-cmd-icon" aria-hidden><InboxOutlined /></span>
                <span className="af-cmd-label">{t('command.action_open_reviews')}</span>
              </Command.Item>
            )}
            <Command.Item onSelect={() => run(() => setTheme(theme === 'dark' ? 'light' : 'dark'))}>
              <span className="af-cmd-icon" aria-hidden><BulbOutlined /></span>
              <span className="af-cmd-label">{t('command.action_toggle_theme')}</span>
            </Command.Item>
            <Command.Item onSelect={() => go('/profile')}>
              <span className="af-cmd-icon" aria-hidden><UserOutlined /></span>
              <span className="af-cmd-label">{t('command.action_profile')}</span>
            </Command.Item>
          </Command.Group>
          <Command.Group heading={t('command.group_pages')}>
            {hubGroups(visibleGroups).length > 0 && page({ item: settingsNavItem(t) }, 'page')}
            {entries.map((e) => page(e, 'page'))}
          </Command.Group>
          {typed === '' && queries && queries.content.length > 0 && (
            <Command.Group heading={t('command.group_queries')}>
              {queries.content.map((q) => (
                <QueryRow key={q.id} query={q} onSelect={() => go(`/queries/${q.id}`)} />
              ))}
            </Command.Group>
          )}
          <EntityResults
            groups={search.groups}
            inNav={inNav}
            onGo={go}
            onUseTemplate={(picked) =>
              run(() => {
                if (extractPlaceholders(picked.body).length > 0) setTemplate(picked);
                else openTemplate(picked, picked.body);
              })
            }
          />
        </Command.List>
        <ResultTracker
          listRef={listRef}
          movedRef={movedRef}
          onSelectFirst={setSelected}
          settled={typed !== '' && !tooShort && !search.isFetching}
        />
        {/* Outside the listbox, which may hold only options; always there, so changes are announced. */}
        <div className="af-cmd-status" role="status">
          {tooShort && <span>{t('command.min_chars', { count: MIN_SEARCH_LENGTH })}</span>}
          {searching && (
            <span><LoadingOutlined aria-hidden /> {t('command.searching')}</span>
          )}
          {search.failedGroups.length > 0 && <span>{t('command.partial_failure')}</span>}
        </div>
      </Command.Dialog>
      <LoadTemplateModal
        template={template}
        onCancel={() => setTemplate(null)}
        onConfirm={(sql) => {
          if (template) openTemplate(template, sql);
          setTemplate(null);
        }}
      />
    </>
  );
}
