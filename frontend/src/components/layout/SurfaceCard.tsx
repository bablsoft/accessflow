import { useId, useState } from 'react';
import type { ReactNode } from 'react';
import { RightOutlined } from '@ant-design/icons';
import './layout.css';

interface SurfaceCardProps {
  title?: ReactNode;
  icon?: ReactNode;
  /** Rendered at the end of the header row. */
  extra?: ReactNode;
  /** Adds the standard inner padding; leave off for tables and other full-bleed content. */
  padded?: boolean;
  /** Turns the title into a disclosure button that shows or hides the body. Needs a `title`. */
  collapsible?: boolean;
  /** Initial state of a collapsible card. */
  defaultCollapsed?: boolean;
  /** One line shown in the header only while the card is collapsed. */
  collapsedSummary?: ReactNode;
  children: ReactNode;
}

/** The app's one bordered surface. Use it instead of a hand-rolled box. */
export function SurfaceCard({
  title,
  icon,
  extra,
  padded = false,
  collapsible = false,
  defaultCollapsed = false,
  collapsedSummary,
  children,
}: SurfaceCardProps) {
  const canCollapse = collapsible && title !== undefined;
  const [collapsed, setCollapsed] = useState(canCollapse && defaultCollapsed);
  const bodyId = useId();
  const hasHeader = title !== undefined || icon !== undefined || extra !== undefined;
  const body = padded ? <div className="af-surface-body--padded">{children}</div> : children;

  if (canCollapse) {
    return (
      <section className={`af-surface${collapsed ? ' af-surface--collapsed' : ''}`}>
        <div className="af-surface-header">
          <button
            type="button"
            className="af-surface-toggle"
            aria-expanded={!collapsed}
            aria-controls={bodyId}
            onClick={() => setCollapsed((c) => !c)}
          >
            <RightOutlined className="af-surface-chevron" aria-hidden />
            {icon && (
              <span className="af-surface-icon" aria-hidden>
                {icon}
              </span>
            )}
            <span className="af-surface-title">{title}</span>
          </button>
          {collapsed && collapsedSummary !== undefined && (
            <span className="af-surface-summary">{collapsedSummary}</span>
          )}
          {extra}
        </div>
        <div id={bodyId} hidden={collapsed}>
          {body}
        </div>
      </section>
    );
  }

  return (
    <section className="af-surface">
      {hasHeader && (
        <div className="af-surface-header">
          {icon && <span className="af-surface-icon">{icon}</span>}
          {title !== undefined && <span className="af-surface-title">{title}</span>}
          {extra}
        </div>
      )}
      {body}
    </section>
  );
}

interface SectionProps {
  title: ReactNode;
  description?: ReactNode;
  children: ReactNode;
}

/** A titled group of fields on a settings form. */
export function Section({ title, description, children }: SectionProps) {
  return (
    <section className="af-section">
      <h2 className="af-section-title">{title}</h2>
      {description && <p className="af-section-description">{description}</p>}
      <div className="af-section-content">{children}</div>
    </section>
  );
}
