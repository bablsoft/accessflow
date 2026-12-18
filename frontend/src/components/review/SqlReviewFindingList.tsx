import { useTranslation } from 'react-i18next';
import { Pill } from '@/components/common/Pill';
import { sqlReviewSeverityColor } from '@/utils/riskColors';
import { sqlReviewSeverityLabel } from '@/utils/enumLabels';
import type { SqlReviewFinding } from '@/types/api';

interface SqlReviewFindingListProps {
  findings: readonly SqlReviewFinding[];
  /** 'compact' is the editor strip; 'card' the reviewer detail card. */
  density?: 'compact' | 'card';
}

/**
 * One row per deterministic SQL review finding (#865): severity pill, the line it sits on (or the
 * statement inside a BEGIN … COMMIT envelope when the parser gave no position), and the message the
 * backend already rendered in the reader's locale. Shared by the editor strip and the reviewer
 * surfaces so the two never describe a finding differently.
 */
export function SqlReviewFindingList({ findings, density = 'card' }: SqlReviewFindingListProps) {
  const { t } = useTranslation();
  return (
    <ul
      className="u-m-0 u-p-0"
      style={{
        listStyle: 'none',
        display: 'grid',
        // Pill and line columns size to their widest entry (labels vary by locale), so every
        // message starts at the same x.
        gridTemplateColumns: 'max-content max-content minmax(0, 1fr)',
        columnGap: 8,
        rowGap: density === 'compact' ? 4 : 8,
      }}
    >
      {findings.map((finding, index) => {
        const colors = sqlReviewSeverityColor(finding.severity);
        return (
          <li
            key={`${finding.rule_id}-${finding.statement_index}-${finding.line_number ?? 'x'}-${index}`}
            data-testid="sql-review-finding"
            data-severity={finding.severity}
            className="u-items-start u-leading-normal"
            style={{
              display: 'grid',
              gridTemplateColumns: 'subgrid',
              gridColumn: '1 / -1',
              fontSize: density === 'compact' ? 12 : 13,
            }}
          >
            <Pill
              fg={colors.fg}
              bg={colors.bg}
              border={colors.border}
              size="sm"
              style={{ justifySelf: 'start' }}
            >
              {sqlReviewSeverityLabel(t, finding.severity)}
            </Pill>
            <span className="mono muted u-text-2xs u-shrink-0 u-mt-1">
              {finding.line_number !== undefined
                ? t('editor.sql_review_line', { line: finding.line_number })
                : t('editor.sql_review_statement', { index: finding.statement_index + 1 })}
            </span>
            <span className="u-min-w-0">{finding.message}</span>
          </li>
        );
      })}
    </ul>
  );
}
