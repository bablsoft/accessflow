import { Button } from 'antd';
import { QuestionCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { DetailCard } from '@/components/common/DetailCard';
import type { QueryDetail } from '@/types/api';
import { queryDecisionCauseLabel, queryDecisionFactorLabel } from '@/utils/enumLabels';
import { statusColor } from '@/utils/statusColors';
import { deriveQueryOutcome } from './queryOutcome';
import './query-detail.css';

interface QueryOutcomeCardProps {
  query: QueryDetail;
  /** Brings the page's SQL review findings into view. */
  onShowSqlReview: () => void;
}

/** One sentence for why the query is in its current status, and what contributed (#1452). */
export function QueryOutcomeCard({ query, onShowSqlReview }: QueryOutcomeCardProps) {
  const { t } = useTranslation();
  const outcome = deriveQueryOutcome(query);
  if (!outcome) return null;

  const { headline, reason, factors } = outcome;
  return (
    <DetailCard
      title={t('queries.detail.outcome.title')}
      icon={<QuestionCircleOutlined style={{ color: statusColor(outcome.tone).fg }} aria-hidden />}
    >
      <div className="qd-outcome" data-testid="query-outcome">
        <p className="qd-outcome-headline">
          {'cause' in headline
            ? queryDecisionCauseLabel(t, headline.cause)
            : t(`queries.detail.outcome.headline.${headline.key}`, headline.args)}
        </p>
        {reason && (
          <p className="qd-outcome-reason">{t('queries.detail.outcome.policy_reason', { reason })}</p>
        )}
        {factors.length > 0 && (
          <ul className="qd-outcome-factors">
            {factors.map(({ factor, link }) => (
              <li key={factor}>
                {queryDecisionFactorLabel(t, factor)}
                {link === 'sql_review' && (
                  <>
                    {' '}
                    <Button type="link" size="small" className="qd-outcome-link" onClick={onShowSqlReview}>
                      {t('queries.detail.outcome.link_sql_review')}
                    </Button>
                  </>
                )}
                {link === 'my_access' && (
                  <>
                    {' '}
                    <Link to="/my-access">{t('queries.detail.outcome.link_my_access')}</Link>
                  </>
                )}
              </li>
            ))}
          </ul>
        )}
      </div>
    </DetailCard>
  );
}
