import { useMemo, useState } from 'react';
import { Skeleton } from 'antd';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EmptyState } from '@/components/common/EmptyState';
import { LoadError } from '@/components/common/LoadError';
import {
  CHECKUP_PATH,
  flattenNav,
  hubGroups,
  visibleNavGroups,
  type NavItem,
} from '@/components/common/navModel';
import { PageHeader } from '@/components/common/PageHeader';
import { buildNavGroups } from '@/components/common/Sidebar';
import {
  FilterBar,
  Page,
  PageBody,
  StatusTag,
  SurfaceCard,
  type StatusTone,
} from '@/components/layout';
import { useConfigurationCheckup } from '@/hooks/useConfigurationCheckup';
import { CheckupCounts } from '@/pages/admin/checkup/CheckupTags';
import { summarise } from '@/pages/admin/checkup/configurationCheckup';
import { useAuthStore } from '@/store/authStore';
import {
  cardStatus,
  filterHub,
  hasCheckupArea,
  HUB_DESCRIPTION_KEYS,
  type HubCardStatus,
} from './settingsHub';
import { useSwitchedOffSurfaceWork } from '@/hooks/useSwitchedOffSurfaceWork';
import './settings-hub.css';

const STATUS_TONES: Record<HubCardStatus, StatusTone> = {
  attention: 'warning',
  configured: 'success',
  not_configured: 'neutral',
};

/** Every configuration page the user's own menu offers, as cards (#1465). */
export default function SettingsHubPage() {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const [query, setQuery] = useState('');
  const checkup = useConfigurationCheckup();

  const switchedOffWork = useSwitchedOffSurfaceWork(user);
  const groups = useMemo(
    () => (user ? hubGroups(visibleNavGroups(buildNavGroups(t), user, switchedOffWork)) : []),
    [t, user, switchedOffWork],
  );
  const describe = (item: NavItem) => {
    const key = HUB_DESCRIPTION_KEYS[item.id];
    return key ? t(key) : '';
  };
  const shown = filterHub(groups, query, describe);
  const total = flattenNav(groups).length;
  const summary = checkup.data && summarise(checkup.data);

  const card = (item: NavItem) => {
    const status = cardStatus(item.id, checkup.data);
    const statusId = `af-hub-status-${item.id}`;
    const descriptionId = `af-hub-description-${item.id}`;
    return (
      <li key={item.id} className="af-hub-card">
        <SurfaceCard
          padded
          icon={<span aria-hidden>{item.icon}</span>}
          // The card's one link; its ::after stretches the hit area over the whole card.
          title={
            <Link
              to={item.to}
              className="af-hub-card-link"
              aria-describedby={status ? `${statusId} ${descriptionId}` : descriptionId}
            >
              {item.label}
            </Link>
          }
          extra={
            status ? (
              <span id={statusId}>
                <StatusTag tone={STATUS_TONES[status]} size="sm" withDot>
                  {t(`admin.hub.status_${status}`)}
                </StatusTag>
              </span>
            ) : (
              checkup.isLoading &&
              hasCheckupArea(item.id) && (
                <Skeleton.Button active size="small" className="af-hub-pill-loading" />
              )
            )
          }
        >
          <p id={descriptionId} className="af-hub-card-description">
            {describe(item)}
          </p>
        </SurfaceCard>
      </li>
    );
  };

  const cards = (items: NavItem[]) =>
    items.length > 0 && <ul className="af-hub-grid">{items.map(card)}</ul>;

  return (
    <Page>
      <PageHeader
        title={t('admin.hub.title')}
        subtitle={t('admin.hub.subtitle')}
        docsAnchor="cfg-settings-hub"
      />
      {total > 0 && (
        <FilterBar>
          <FilterBar.Search
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t('admin.hub.search_placeholder')}
            aria-label={t('admin.hub.search_placeholder')}
          />
          <FilterBar.Count>
            {t('admin.hub.shown_count', { shown: flattenNav(shown).length, total })}
          </FilterBar.Count>
        </FilterBar>
      )}
      <PageBody>
        {checkup.isError && (
          <div className="u-mb-4">
            <LoadError
              title={t('admin.hub.status_load_error')}
              error={checkup.error}
              onRetry={() => void checkup.refetch()}
              retrying={checkup.isFetching}
            />
          </div>
        )}
        {summary && !summary.clear && (
          <div className="af-hub-checkup">
            <CheckupCounts summary={summary} />
            <Link to={CHECKUP_PATH}>{t('admin.hub.open_checkup')}</Link>
          </div>
        )}
        {total === 0 && (
          <EmptyState
            title={t('admin.hub.no_access_title')}
            description={t('admin.hub.no_access_description')}
          />
        )}
        {total > 0 && shown.length === 0 && <EmptyState title={t('admin.hub.empty')} />}
        {shown.map((group) => (
          <section
            key={group.id}
            className="af-hub-group"
            aria-labelledby={`af-hub-group-${group.id}`}
          >
            <h2 id={`af-hub-group-${group.id}`} className="af-hub-group-title">
              {group.label}
            </h2>
            {cards(group.items)}
            {group.subgroups.map((sub) => (
              <div key={sub.id} className="af-hub-subgroup">
                <h3 className="af-hub-subgroup-title">{sub.label}</h3>
                {cards(sub.items)}
              </div>
            ))}
          </section>
        ))}
      </PageBody>
    </Page>
  );
}
