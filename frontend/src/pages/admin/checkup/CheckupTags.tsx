import { useTranslation } from 'react-i18next';
import { StatusTag, type StatusTone } from '@/components/layout';
import type { ConfigurationSeverity } from '@/types/api';
import { fmtNum } from '@/utils/dateFormat';
import { configurationCheckStatusLabel, configurationSeverityLabel } from '@/utils/enumLabels';
import type { CheckupSummary } from './configurationCheckup';

const SEVERITY_TONES: Record<ConfigurationSeverity, StatusTone> = {
  CRITICAL: 'danger',
  WARNING: 'warning',
  INFO: 'info',
};

export function SeverityTag({ severity }: { severity: ConfigurationSeverity }) {
  const { t } = useTranslation();
  return (
    <StatusTag tone={SEVERITY_TONES[severity] ?? 'neutral'} size="sm" withDot>
      {configurationSeverityLabel(t, severity)}
    </StatusTag>
  );
}

/** The open findings per severity and the checks that could not run, e.g. "Critical: 2". */
export function CheckupCounts({ summary }: { summary: CheckupSummary }) {
  const { t } = useTranslation();
  const count = (label: string, value: number) =>
    t('admin.checkup.count', { label, value: fmtNum(value) });
  return (
    <span className="u-inline-flex u-wrap u-gap-2">
      {summary.findings.map((f) => (
        <StatusTag key={f.severity} tone={SEVERITY_TONES[f.severity]} size="sm" withDot>
          {count(configurationSeverityLabel(t, f.severity), f.count)}
        </StatusTag>
      ))}
      {summary.errors > 0 && (
        <StatusTag size="sm" withDot>
          {count(configurationCheckStatusLabel(t, 'ERROR'), summary.errors)}
        </StatusTag>
      )}
    </span>
  );
}
