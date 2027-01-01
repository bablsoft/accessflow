import {
  Children,
  cloneElement,
  isValidElement,
  useEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactElement,
  type ReactNode,
} from 'react';
import { Button, Input, Tabs, Tooltip } from 'antd';
import { EllipsisOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useConfirm } from '@/components/layout/useConfirm';
import {
  EDITOR_TAB_TITLE_MAX,
  EDITOR_TABS_MAX,
  isTabBlank,
  type EditorTab,
} from './editorTabs';

const ACTIVE_TAB = '[aria-selected="true"]';

interface EditorTabStripProps {
  /** Prefix of the DOM ids: the tab of `x` is `${id}-tab-x`. */
  id: string;
  /** DOM id of the element that shows the active tab. */
  panelId: string;
  tabs: EditorTab[];
  activeId: string;
  datasourceName: (tab: EditorTab) => string | undefined;
  onActivate: (id: string) => void;
  onAdd: () => void;
  onClose: (id: string) => void;
  onRename: (id: string, title: string) => void;
}

/**
 * The open queries, as tabs without panels of their own: AntD keeps inactive panels mounted, so the
 * page renders the active query below instead.
 */
export function EditorTabStrip({
  id,
  panelId,
  tabs,
  activeId,
  datasourceName,
  onActivate,
  onAdd,
  onClose,
  onRename,
}: EditorTabStripProps) {
  const { t } = useTranslation();
  const confirm = useConfirm();
  const rootRef = useRef<HTMLDivElement>(null);
  const [renamingId, setRenamingId] = useState<string | null>(null);
  const atCap = tabs.length >= EDITOR_TABS_MAX;

  const focusTab = (selector: string) =>
    rootRef.current?.querySelector<HTMLElement>(`[role="tab"]${selector}`)?.focus();
  // Set when the focused control goes away with the next render.
  const focusAfterRender = useRef<string | null>(null);
  useEffect(() => {
    if (focusAfterRender.current) focusTab(focusAfterRender.current);
    focusAfterRender.current = null;
  });

  const titleOf = (tab: EditorTab) =>
    tab.title ?? t('editor.tabs.default_title', { n: tabs.indexOf(tab) + 1 });

  const requestClose = (tabId: string) => {
    const tab = tabs.find((candidate) => candidate.id === tabId);
    if (!tab) return;
    if (isTabBlank(tab)) {
      focusAfterRender.current = ACTIVE_TAB;
      onClose(tabId);
      return;
    }
    let closed = false;
    confirm({
      title: t('editor.tabs.close_confirm_title', { title: titleOf(tab) }),
      content: t('editor.tabs.close_confirm_body'),
      okText: t('editor.tabs.close_confirm_ok'),
      onOk: () => {
        closed = true;
        onClose(tabId);
      },
      afterClose: () => {
        if (closed) focusTab(ACTIVE_TAB);
      },
    });
  };

  const add = () => {
    // The button is about to be disabled, which would drop the focus.
    if (tabs.length + 1 >= EDITOR_TABS_MAX) focusAfterRender.current = ACTIVE_TAB;
    onAdd();
  };

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (event.key !== 'F2') return;
    const tab = (event.target as HTMLElement).closest('[role="tab"]');
    const tabId = tab?.closest<HTMLElement>('[data-node-key]')?.dataset.nodeKey;
    if (!tabId) return;
    event.preventDefault();
    setRenamingId(tabId);
  };

  const label = (tab: EditorTab) => {
    const title = titleOf(tab);
    if (tab.id === renamingId) {
      return (
        <RenameInput
          title={title}
          label={t('editor.tabs.rename')}
          onDone={(next, byKeyboard) => {
            // The default label is a number that moves with the tab, so it is never kept as a title.
            if (next !== null && next !== title) onRename(tab.id, next);
            if (byKeyboard) focusAfterRender.current = `[id="${id}-tab-${tab.id}"]`;
            setRenamingId(null);
          }}
        />
      );
    }
    return (
      <span
        className="af-editor-tab-label"
        title={datasourceName(tab)}
        onDoubleClick={() => setRenamingId(tab.id)}
      >
        <span className="af-editor-tab-title">{title}</span>{' '}
        {tab.sql.trim() && (
          <span className="af-editor-tab-dot" role="img" aria-label={t('editor.tabs.has_query')} />
        )}
      </span>
    );
  };

  const nameTab = (node: ReactElement) => {
    const index = tabs.findIndex((candidate) => candidate.id === node.key);
    const tab = tabs[index];
    return tab
      ? nameTabParts(node, {
          tab: {
            'aria-controls': panelId,
            'aria-posinset': index + 1,
            'aria-setsize': tabs.length,
          },
          close: t('editor.tabs.close', { title: titleOf(tab) }),
        })
      : node;
  };

  return (
    <div ref={rootRef} className="af-editor-tabs" data-testid="editor-tabs" onKeyDown={onKeyDown}>
      <Tabs
        id={id}
        type="editable-card"
        size="small"
        hideAdd
        animated={false}
        activeKey={activeId}
        onChange={onActivate}
        onEdit={(target, action) => {
          if (action === 'remove' && typeof target === 'string') requestClose(target);
        }}
        items={tabs.map((tab) => ({ key: tab.id, label: label(tab) }))}
        more={{ icon: <EllipsisOutlined aria-label={t('editor.tabs.more')} /> }}
        locale={{
          dropdownAriaLabel: t('editor.tabs.more'),
          removeAriaLabel: t('editor.tabs.close_listed'),
        }}
        renderTabBar={(props, DefaultTabBar) => (
          <DefaultTabBar {...props}>{nameTab}</DefaultTabBar>
        )}
      />
      <Tooltip
        title={
          atCap ? t('editor.tabs.limit_reached', { max: EDITOR_TABS_MAX }) : t('editor.tabs.add')
        }
      >
        <Button
          type="text"
          size="small"
          icon={<PlusOutlined />}
          disabled={atCap}
          aria-label={t('editor.tabs.add')}
          data-testid="editor-tab-add"
          onClick={add}
        />
      </Tooltip>
    </div>
  );
}

/**
 * AntD has one name for all close buttons, points every tab at an empty panel of its own and adds
 * an English "Tab 1 of 3" to the focused one. This names the button after its tab, points the tab
 * at the element that shows it, and gives its position as attributes, which need no translation.
 */
function nameTabParts(
  node: ReactElement,
  names: { tab: Record<string, string | number>; close: string },
): ReactElement {
  const { children } = node.props as { children?: ReactNode };
  return cloneElement(
    node,
    undefined,
    Children.map(children, (child) => {
      if (!isValidElement<Record<string, unknown>>(child)) return child;
      if (child.props.role === 'tab') {
        return cloneElement(
          child,
          names.tab,
          Children.map(child.props.children as ReactNode, (part) =>
            isValidElement<Record<string, unknown>>(part) && part.props['aria-live'] ? null : part,
          ),
        );
      }
      return child.type === 'button' ? cloneElement(child, { 'aria-label': names.close }) : child;
    }),
  );
}

interface RenameInputProps {
  title: string;
  label: string;
  /** `null` when the change was given up. */
  onDone: (title: string | null, byKeyboard: boolean) => void;
}

/**
 * It sits inside the tab, which takes Space, the arrows and Backspace as tab commands and pulls the
 * focus to itself, so none of these events may reach it.
 */
function RenameInput({ title, label, onDone }: RenameInputProps) {
  return (
    <Input
      autoFocus
      size="small"
      className="af-editor-tab-rename"
      defaultValue={title}
      maxLength={EDITOR_TAB_TITLE_MAX}
      aria-label={label}
      onFocus={(event) => {
        event.stopPropagation();
        event.target.select();
      }}
      onBlur={(event) => {
        event.stopPropagation();
        onDone(event.target.value, false);
      }}
      onPressEnter={(event) => onDone(event.currentTarget.value, true)}
      onKeyDown={(event) => {
        event.stopPropagation();
        if (event.key === 'Escape' && !event.nativeEvent.isComposing) onDone(null, true);
      }}
    />
  );
}
