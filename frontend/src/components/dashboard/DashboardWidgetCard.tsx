import type { ReactNode } from 'react';
import { ColumnWidthOutlined, DownOutlined, HolderOutlined, RightOutlined } from '@ant-design/icons';
import { useSortable } from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { useTranslation } from 'react-i18next';
import type { DashboardWidgetId, DashboardWidgetSize } from '@/store/preferencesStore';

interface DashboardWidgetCardProps {
  id: DashboardWidgetId;
  title: string;
  badge?: number;
  collapsed: boolean;
  /** Tracks (of 12) the card occupies in its packed row. */
  span: number;
  /** The width the resize button moves to; omitted where the grid is a single column. */
  nextSize?: DashboardWidgetSize;
  onToggleCollapsed: () => void;
  onResize: () => void;
  children: ReactNode;
}

/**
 * A drag-sortable, collapsible, resizable card hosting a dashboard widget. The drag handle is the
 * only draggable affordance so inner buttons/links stay clickable; collapse hides the body but
 * keeps the card in the layout; the resize button steps through the four widths. Every expanded
 * card has the same body height, so the cards in a row always line up. Keyboard-accessible via
 * dnd-kit's keyboard sensor on the handle.
 */
export function DashboardWidgetCard({
  id,
  title,
  badge,
  collapsed,
  span,
  nextSize,
  onToggleCollapsed,
  onResize,
  children,
}: DashboardWidgetCardProps) {
  const { t } = useTranslation();
  const { attributes, listeners, setNodeRef, transform, transition, isDragging } = useSortable({ id });

  const classes = ['af-widget', `af-span-${span}`];
  if (collapsed) classes.push('is-collapsed');
  if (isDragging) classes.push('is-dragging');

  return (
    <section
      ref={setNodeRef}
      style={{ transform: CSS.Transform.toString(transform), transition }}
      className={classes.join(' ')}
      data-testid={`dashboard-widget-${id}`}
      aria-label={title}
    >
      <div className="af-surface af-widget-card">
        <header className="af-widget-header">
          <button
            type="button"
            className="af-icon-btn af-widget-handle"
            aria-label={t('dashboard.drag_handle', { title })}
            {...attributes}
            {...listeners}
          >
            <HolderOutlined />
          </button>
          <h2 className="af-widget-title" title={title}>{title}</h2>
          {typeof badge === 'number' && badge > 0 && (
            <span className="af-widget-count mono">{badge}</span>
          )}
          <div className="af-widget-tools">
            {nextSize && (
              <button
                type="button"
                className="af-icon-btn af-widget-size-toggle"
                aria-label={t('dashboard.resize', {
                  title,
                  size: t(`dashboard.size.${nextSize}`),
                })}
                onClick={onResize}
              >
                <ColumnWidthOutlined />
              </button>
            )}
            <button
              type="button"
              className="af-icon-btn"
              aria-label={collapsed ? t('dashboard.expand') : t('dashboard.collapse')}
              aria-expanded={!collapsed}
              onClick={onToggleCollapsed}
            >
              {collapsed ? <RightOutlined /> : <DownOutlined />}
            </button>
          </div>
        </header>
        {!collapsed && <div className="af-widget-body">{children}</div>}
      </div>
    </section>
  );
}
