import { useRef, useState } from 'react';
import { App, Button, Dropdown, Select } from 'antd';
import type { MenuProps } from 'antd';
import { EllipsisOutlined } from '@ant-design/icons';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { createSavedView, deleteSavedView, savedViewKeys, updateSavedView } from '@/api/savedViews';
import type { ColumnOption } from '@/hooks/useColumnVisibility';
import type { ListUrlState } from '@/hooks/useListUrlState';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { useApplyView, useReplaceHiddenColumns, useSavedViews } from '@/hooks/useSavedViews';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ListKey, SavedView, SaveSavedViewInput } from '@/types/api';
import { apiErrorMessage } from '@/utils/apiErrors';
import type { ListUrlSpec } from '@/utils/listUrlParams';
import { captureViewState, viewMatches } from '@/utils/savedViewState';
import { showApiError } from '@/utils/showApiError';
import { SaveViewModal } from './SaveViewModal';
import { useConfirm } from './useConfirm';
import './layout.css';

interface SavedViewsPickerProps<S extends ListUrlSpec> {
  listKey: ListKey;
  listState: ListUrlState<S>;
  /** The entries of the list's `ColumnChooser`. */
  columns: ColumnOption[];
  /** Runs after the user picks a view. */
  onApply?: () => void;
}

/** The option for the list without filters. Views have UUIDs, so it cannot be one of them. */
const ALL = 'all';

/**
 * Saves, applies and manages the user's views of one list (#1507). The view in use is not stored
 * anywhere: it is the one that matches what the list shows. The last match is remembered here while
 * the page is open, so that a changed view can still be updated or restored.
 */
export function SavedViewsPicker<S extends ListUrlSpec>({
  listKey,
  listState,
  columns,
  onApply,
}: SavedViewsPickerProps<S>) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const confirm = useConfirm();
  const queryClient = useQueryClient();
  const viewsQuery = useSavedViews(listKey);
  const failure = useLoadFailure(viewsQuery);
  const apply = useApplyView(listKey, listState);
  const replaceHiddenColumns = useReplaceHiddenColumns(listKey);
  const hidden = usePreferencesStore((s) => s.listColumns[listKey]) ?? [];
  const actionsButton = useRef<HTMLButtonElement>(null);
  // The menu item that opened a dialog is hidden by then, so the focus cannot return to it.
  const focusActions = () => actionsButton.current?.focus();
  // `renames` is the view the dialog was opened for: another one may become active behind it.
  const [dialog, setDialog] = useState<{ renames?: SavedView } | null>(null);
  // The view the user chose, which decides between views that show the same list.
  const [pickedId, setPickedId] = useState<string | null>(null);
  const [lastMatchId, setLastMatchId] = useState<string | null>(null);

  const { spec, values } = listState;
  const views = viewsQuery.data ?? [];
  const hideable = columns.filter(({ locked }) => !locked).map(({ key }) => key);
  const current = captureViewState(values, hidden, spec);
  const showsCurrent = (state: unknown) => viewMatches(state, current, spec, hideable);

  const matching = views.filter(({ state }) => showsCurrent(state));
  const unfiltered = showsCurrent({});
  const matched =
    matching.find(({ id }) => id === pickedId) ?? (unfiltered ? undefined : matching[0]);
  if (matched && matched.id !== lastMatchId) setLastMatchId(matched.id);
  if (!matched && unfiltered && lastMatchId !== null) setLastMatchId(null);
  const active =
    matched ?? (unfiltered ? undefined : views.find(({ id }) => id === lastMatchId));
  const modified = active !== undefined && !matched;

  const onError = (err: unknown) =>
    showApiError(message, err, (e) => apiErrorMessage(e, () => t('lists.views.save_error')));
  // Also after a failure: a view changed on another device is one reason for it.
  const onSettled = () =>
    void queryClient.invalidateQueries({ queryKey: savedViewKeys.list(listKey) });

  const save = useMutation({
    mutationFn: ({ id, input }: { id?: string; input: SaveSavedViewInput }) =>
      id ? updateSavedView(id, input) : createSavedView(listKey, input),
    onSuccess: (view, { id }) => {
      if (!id) setPickedId(view.id);
      setDialog(null);
      message.success(t('lists.views.saved'));
    },
    onError,
    onSettled,
  });
  const remove = useMutation({
    mutationFn: deleteSavedView,
    // Not returned: the toast is a promise, and the mutation would stay pending until it closes.
    onSuccess: () => {
      message.success(t('lists.views.deleted'));
    },
    onError,
    onSettled,
  });

  /** A write replaces the whole view; `state` goes back as it came unless it is what changes. */
  const update = (view: SavedView, patch: Partial<SaveSavedViewInput>) =>
    save.mutate({
      id: view.id,
      input: { name: view.name, is_default: view.is_default, state: view.state, ...patch },
    });

  const pick = (id: string) => {
    const view = views.find((v) => v.id === id);
    setPickedId(view?.id ?? null);
    if (view) {
      apply(view.state);
    } else {
      listState.reset();
      replaceHiddenColumns([]);
    }
    onApply?.();
  };

  const askToDelete = (view: SavedView) =>
    confirm({
      title: t('lists.views.delete_confirm_title'),
      content: t('lists.views.delete_confirm_body', { name: view.name }),
      onOk: () => remove.mutateAsync(view.id).catch(() => undefined),
      afterClose: focusActions,
    });

  if (failure && !viewsQuery.data) {
    return (
      <span className="af-saved-views" role="status">
        <span className="af-saved-views-hint">{t('lists.views.load_error')}</span>
        <Button size="small" loading={failure.retrying} onClick={failure.retry}>
          {t('common.retry')}
        </Button>
      </span>
    );
  }

  const actions: MenuProps['items'] = [
    active && modified
      ? {
          key: 'update',
          label: t('lists.views.update', { name: active.name }),
          onClick: () => update(active, { state: current }),
        }
      : null,
    { key: 'save_as', label: t('lists.views.save_as'), onClick: () => setDialog({}) },
    ...(active
      ? [
          { key: 'divider', type: 'divider' as const },
          { key: 'rename', label: t('lists.views.rename'), onClick: () => setDialog({ renames: active }) },
          {
            key: 'default',
            label: t(active.is_default ? 'lists.views.remove_default' : 'lists.views.set_default'),
            onClick: () => update(active, { is_default: !active.is_default }),
          },
          {
            key: 'delete',
            danger: true,
            label: t('common.delete'),
            onClick: () => askToDelete(active),
          },
        ]
      : []),
  ];

  return (
    <span className="af-saved-views">
      {/* On Tab, the Select would pick the highlighted option and so replace the filters. */}
      <span
        onKeyDownCapture={(event) => {
          if (event.key === 'Tab') event.stopPropagation();
        }}
      >
        <Select<string>
          aria-label={t('lists.views.label')}
          placeholder={t('lists.views.label')}
          className="u-w-md"
          loading={viewsQuery.isPending}
          value={active?.id ?? (unfiltered ? ALL : null)}
          // Not `onChange`: picking the view in use again must drop the changes made to it.
          onSelect={pick}
          options={[
            { value: ALL, label: t('lists.views.all') },
            ...views.map(({ id, name, is_default }) => ({
              value: id,
              label: name,
              // Screen readers get the label of an option, not what `optionRender` draws.
              'aria-label': is_default ? `${name}, ${t('lists.views.default_badge')}` : name,
            })),
          ]}
          labelRender={({ label }) => (
            <span className="af-saved-views-option">
              <span className="af-saved-views-name">{label}</span>
              {modified && (
                <span className="af-saved-views-hint">{t('lists.views.modified_hint')}</span>
              )}
            </span>
          )}
          optionRender={({ value, label }) => (
            <span className="af-saved-views-option">
              <span className="af-saved-views-name">{label}</span>
              {views.some(({ id, is_default }) => id === value && is_default) && (
                <span className="af-saved-views-hint">{t('lists.views.default_badge')}</span>
              )}
            </span>
          )}
        />
      </span>
      {/* Its menu is rendered in here, where the review queue ignores its decision keys. */}
      <Dropdown
        trigger={['click']}
        menu={{ items: actions }}
        getPopupContainer={(node) => node.parentElement ?? document.body}
      >
        <Button
          ref={actionsButton}
          icon={<EllipsisOutlined />}
          aria-label={t('lists.views.actions')}
          loading={save.isPending || remove.isPending}
        />
      </Dropdown>
      <SaveViewModal
        mode={dialog?.renames ? 'rename' : 'create'}
        open={dialog !== null}
        initialName={dialog?.renames?.name}
        saving={save.isPending}
        onCancel={() => setDialog(null)}
        afterClose={focusActions}
        onSubmit={({ name, make_default: makeDefault = false }) => {
          const renamed = dialog?.renames;
          if (renamed) update(views.find(({ id }) => id === renamed.id) ?? renamed, { name });
          else save.mutate({ input: { name, is_default: makeDefault, state: current } });
        }}
      />
    </span>
  );
}
