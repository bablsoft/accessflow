import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';

/** The empty-state pointer to the presets page. Render it only for `canManageGovernancePresets`. */
export function GovernancePresetHint() {
  const { t } = useTranslation();
  return (
    <span className="u-text-sm">
      {t('admin.governance_presets.hint')}{' '}
      <Link to="/admin/governance-presets">{t('admin.governance_presets.hint_link')}</Link>
    </span>
  );
}
