import type { ReactNode } from 'react';
import { InboxOutlined } from '@ant-design/icons';
import './common.css';

interface EmptyStateProps {
  title: string;
  description?: string;
  icon?: ReactNode;
  action?: ReactNode;
  /** `sm` is the compact variant for dashboard widgets and other dense hosts. */
  size?: 'md' | 'sm';
  /** The title's element: a heading when this block stands in for a page or a page's content. */
  titleAs?: 'div' | 'h1' | 'h2';
}

export function EmptyState({
  title,
  description,
  icon,
  action,
  size = 'md',
  titleAs: Title = 'div',
}: EmptyStateProps) {
  return (
    <div className={size === 'sm' ? 'af-empty af-empty--sm' : 'af-empty'}>
      <div className="af-empty-icon" aria-hidden>
        {icon ?? <InboxOutlined />}
      </div>
      <Title className="af-empty-title">{title}</Title>
      {description && <div className="af-empty-description">{description}</div>}
      {action && <div className="af-empty-action">{action}</div>}
    </div>
  );
}
