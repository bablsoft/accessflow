import { useId, useRef, useState, type FocusEvent, type KeyboardEvent } from 'react';
import { Button, Checkbox, Popover } from 'antd';
import { TableOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { ColumnOption } from '@/hooks/useColumnVisibility';
import { usePreferencesStore } from '@/store/preferencesStore';
import type { ListKey } from '@/types/api';
import './layout.css';

interface ColumnChooserProps {
  listKey: ListKey;
  columns: ColumnOption[];
}

/**
 * Hides and shows the columns of one list (#1506). A `Popover`, not a `Dropdown`: that one keeps Tab
 * for its menu and would close before the keyboard reached a checkbox. The panel is rendered next to
 * the button, so Tab leads into it. A column the screen has no room for is not offered.
 */
export function ColumnChooser({ listKey, columns }: ColumnChooserProps) {
  const { t } = useTranslation();
  const hidden = usePreferencesStore((s) => s.listColumns[listKey]) ?? [];
  const setHiddenColumns = usePreferencesStore((s) => s.setHiddenColumns);
  const [open, setOpen] = useState(false);
  const panelId = useId();
  const button = useRef<HTMLButtonElement>(null);

  // Keys this version does not know stay stored: a newer one on another device may have hidden them.
  const toggle = (key: string, show: boolean) =>
    setHiddenColumns(
      listKey,
      show ? hidden.filter((k) => k !== key) : [...hidden.filter((k) => k !== key), key],
    );

  const onKeyDown = (event: KeyboardEvent) => {
    if (event.key !== 'Escape' || !open) return;
    event.stopPropagation();
    setOpen(false);
    button.current?.focus();
  };
  const onBlur = (event: FocusEvent) => {
    if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) setOpen(false);
  };

  return (
    <span className="af-column-chooser" onKeyDown={onKeyDown} onBlur={onBlur}>
      <Popover
        trigger="click"
        placement="bottomRight"
        open={open}
        onOpenChange={setOpen}
        getPopupContainer={(node) => node.parentElement ?? document.body}
        content={
          <div
            id={panelId}
            role="group"
            aria-label={t('lists.columns.aria')}
            className="af-column-chooser-panel"
          >
            {columns.filter(({ offScreen }) => !offScreen).map(({ key, label, locked }) => (
              <Checkbox
                key={key}
                checked={locked || !hidden.includes(key)}
                disabled={locked}
                onChange={(e) => toggle(key, e.target.checked)}
              >
                {label}
                {locked && (
                  <span className="af-column-chooser-hint">{t('lists.columns.locked_hint')}</span>
                )}
              </Checkbox>
            ))}
            <Button
              type="link"
              size="small"
              className="af-column-chooser-reset"
              onClick={() => setHiddenColumns(listKey, [])}
            >
              {t('lists.columns.reset')}
            </Button>
          </div>
        }
      >
        {/* The popover describes its trigger with the whole panel. The span keeps that off the button. */}
        <span>
          <Button
            ref={button}
            icon={<TableOutlined />}
            aria-expanded={open}
            aria-controls={open ? panelId : undefined}
          >
            {t('lists.columns.button')}
          </Button>
        </span>
      </Popover>
    </span>
  );
}
