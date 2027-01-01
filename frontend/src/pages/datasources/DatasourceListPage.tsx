import { useMemo, useState, type ReactNode } from 'react';
import { Button, Skeleton } from 'antd';
import { PlusOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { Link, useNavigate } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { PageHeader } from '@/components/common/PageHeader';
import { Pill } from '@/components/common/Pill';
import { ListState } from '@/components/common/ListState';
import { FilterBar, Page, PageBody, StatusTag } from '@/components/layout';
import './datasource-list.css';
import { DatasourceFavoriteButton } from '@/components/datasources/DatasourceFavoriteButton';
import { DatasourceIcon } from '@/components/datasources/DatasourceIcon';
import { datasourceKeys, listDatasources } from '@/api/datasources';
import { listReviewPlans, reviewPlanKeys } from '@/api/reviewPlans';
import { useDatasourceShortcuts } from '@/hooks/useDatasourceShortcuts';
import { useLoadFailure } from '@/hooks/useLoadFailure';
import { groupDatasources } from '@/utils/datasourceOrder';
import { dbTypeLabel, sslModeLabel } from '@/utils/enumLabels';
import type { Datasource, ReviewPlan } from '@/types/api';

export function DatasourceListPage() {
  const { t } = useTranslation();
  const [q, setQ] = useState('');
  const navigate = useNavigate();
  const { ready, favorites, isFavorite, toggleFavorite } = useDatasourceShortcuts();
  const datasourcesQuery = useQuery({
    queryKey: datasourceKeys.list({ size: 100 }),
    queryFn: () => listDatasources({ size: 100 }),
  });
  const failure = useLoadFailure(datasourcesQuery);
  const reviewPlansQuery = useQuery({
    queryKey: reviewPlanKeys.lists(),
    queryFn: listReviewPlans,
  });
  const plansById = useMemo(() => {
    const map = new Map<string, ReviewPlan>();
    for (const plan of reviewPlansQuery.data ?? []) {
      map.set(plan.id, plan);
    }
    return map;
  }, [reviewPlansQuery.data]);
  const datasourcesData = datasourcesQuery.data;
  const total = datasourcesData?.total_elements ?? 0;
  const filtered = useMemo(() => {
    const list = (datasourcesData?.content ?? []).filter(
      (d) => !q || d.name.toLowerCase().includes(q.toLowerCase()),
    );
    // Favourites first, by name. The others keep the order of the server.
    const first = groupDatasources(list, favorites, []).favorites;
    return [...first, ...list.filter((d) => !first.includes(d))];
  }, [q, datasourcesData, favorites]);

  return (
    <Page>
      <PageHeader
        docsAnchor="cfg-datasources"
        title={t('datasources.list.title')}
        subtitle={t('datasources.list.subtitle')}
        actions={
          <Button
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => navigate('/datasources/new')}
          >
            {t('datasources.list.add_button')}
          </Button>
        }
      />
      <FilterBar>
        <FilterBar.Search
          placeholder={t('datasources.list.search_placeholder')}
          aria-label={t('datasources.list.search_placeholder')}
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        <FilterBar.Count>
          {t('datasources.list.count_label', { filtered: filtered.length, total })}
        </FilterBar.Count>
      </FilterBar>
      <PageBody>
        <ListState
          loading={datasourcesQuery.isLoading}
          skeleton={
            <div className="af-ds-grid">
              {[0, 1, 2].map((i) => (
                <div key={i} className="af-ds-card">
                  <Skeleton active avatar={{ shape: 'square' }} paragraph={{ rows: 3 }} />
                </div>
              ))}
            </div>
          }
          failure={failure}
          errorTitle={t('datasources.list.error')}
          empty={filtered.length === 0}
          filtered={!!q}
          onClearFilters={() => setQ('')}
          emptyTitle={t('datasources.list.empty')}
          emptyAction={
            <Button
              type="primary"
              icon={<PlusOutlined />}
              onClick={() => navigate('/datasources/new')}
            >
              {t('datasources.list.add_button')}
            </Button>
          }
        >
          <div className="af-ds-grid">
            {filtered.map((ds) => (
              <DsCard
                key={ds.id}
                ds={ds}
                plan={ds.review_plan_id ? plansById.get(ds.review_plan_id) ?? null : null}
                star={
                  ready && (
                    <DatasourceFavoriteButton
                      className="af-ds-card-star"
                      name={ds.name}
                      favorite={isFavorite(ds.id)}
                      onToggle={() => toggleFavorite(ds.id)}
                    />
                  )
                }
              />
            ))}
          </div>
        </ListState>
      </PageBody>
    </Page>
  );
}

interface CardProps {
  ds: Datasource;
  plan: ReviewPlan | null;
  star: ReactNode;
}

function DsCard({ ds, plan, star }: CardProps) {
  const { t } = useTranslation();
  const planLabel = plan
    ? plan.name
    : ds.review_plan_id
      ? ds.review_plan_id.slice(0, 8)
      : t('datasources.list.stat_plan_unknown');
  return (
    <article className="af-ds-card af-ds-card--link">
      <div className="af-ds-card-head">
        <DatasourceIcon dbType={ds.db_type} size={36} className="af-ds-card-icon" />
        <div className="af-ds-card-titles">
          {/* The name is the card's one link; its ::after stretches the hit area over the card. */}
          <Link to={`/datasources/${ds.id}/settings`} className="af-ds-card-name">
            {ds.name}
          </Link>
          <div className="af-ds-card-host" title={`${ds.host}:${ds.port} / ${ds.database_name ?? ''}`}>
            {ds.host}:{ds.port} / {ds.database_name}
          </div>
        </div>
        <StatusTag tone={ds.active ? 'success' : 'neutral'} size="sm" withDot>
          {t(ds.active ? 'datasources.list.status_active' : 'datasources.list.status_inactive')}
        </StatusTag>
        {star}
      </div>
      <div className="af-ds-card-tags">
        <Pill bg="var(--bg-sunken)" size="sm">
          {dbTypeLabel(t, ds.db_type)}
        </Pill>
        <Pill bg="var(--bg-sunken)" size="sm">
          SSL · {sslModeLabel(t, ds.ssl_mode)}
        </Pill>
        {ds.ai_analysis_enabled && (
          <StatusTag tone="accent" size="sm">
            <ThunderboltOutlined aria-hidden /> AI
          </StatusTag>
        )}
      </div>
      <div className="af-ds-card-plan">
        <div className="af-ds-card-plan-label">{t('datasources.list.stat_plan')}</div>
        {ds.review_plan_id ? (
          <Link
            to={`/admin/review-plans?planId=${encodeURIComponent(ds.review_plan_id)}`}
            className="af-ds-card-plan-link"
          >
            {planLabel}
          </Link>
        ) : (
          <div className="af-ds-card-plan-none">{planLabel}</div>
        )}
      </div>
    </article>
  );
}
