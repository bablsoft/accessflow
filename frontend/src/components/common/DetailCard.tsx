import type { ReactNode } from 'react';
import { SurfaceCard } from '@/components/layout/SurfaceCard';

interface DetailCardProps {
  title: string;
  icon?: ReactNode;
  extra?: ReactNode;
  collapsible?: boolean;
  defaultCollapsed?: boolean;
  collapsedSummary?: ReactNode;
  children: ReactNode;
}

export function DetailCard({
  title,
  icon,
  extra,
  collapsible,
  defaultCollapsed,
  collapsedSummary,
  children,
}: DetailCardProps) {
  return (
    <SurfaceCard
      title={title}
      icon={icon}
      extra={extra}
      collapsible={collapsible}
      defaultCollapsed={defaultCollapsed}
      collapsedSummary={collapsedSummary}
    >
      {children}
    </SurfaceCard>
  );
}
