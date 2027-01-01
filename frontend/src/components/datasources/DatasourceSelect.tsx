import { useMemo } from 'react';
import { Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { DatasourceFavoriteButton } from '@/components/datasources/DatasourceFavoriteButton';
import { useDatasourceShortcuts } from '@/hooks/useDatasourceShortcuts';
import { groupDatasources } from '@/utils/datasourceOrder';
import type { Datasource } from '@/types/api';

interface DatasourceSelectProps {
  value: string | undefined;
  onChange: (id: string) => void;
  /** What the user may pick, as the server listed it. */
  datasources: Datasource[];
  size?: 'small' | 'middle' | 'large';
  className?: string;
  placeholder?: string;
  /** For a `<label htmlFor>`; otherwise pass `aria-label`. */
  id?: string;
  'aria-label'?: string;
}

interface Option {
  value: string;
  label: string;
}

const toOption = (ds: Datasource): Option => ({ value: ds.id, label: ds.name });

/**
 * A searchable datasource picker with a star for the selected one (#1499). Favourites come first,
 * then the last ones used, then the rest, and no datasource is listed twice. Without either, or
 * while they are not known, it is the plain list in the order given.
 */
export function DatasourceSelect({
  value,
  onChange,
  datasources,
  size,
  className,
  placeholder,
  id,
  'aria-label': ariaLabel,
}: DatasourceSelectProps) {
  const { t } = useTranslation();
  const { ready, favorites, recent, isFavorite, toggleFavorite } = useDatasourceShortcuts();
  const selected = datasources.find((ds) => ds.id === value);

  const options = useMemo(() => {
    const groups = groupDatasources(datasources, favorites, recent);
    if (groups.favorites.length === 0 && groups.recent.length === 0) {
      return datasources.map(toOption);
    }
    return [
      { label: t('datasources.picker.group_favorites'), list: groups.favorites },
      { label: t('datasources.picker.group_recent'), list: groups.recent },
      { label: t('datasources.picker.group_all'), list: groups.rest },
    ]
      .filter(({ list }) => list.length > 0)
      .map(({ label, list }) => ({ label, options: list.map(toOption) }));
  }, [datasources, favorites, recent, t]);

  return (
    <div className={`u-flex u-items-center u-gap-1${className ? ` ${className}` : ''}`}>
      <Select<string>
        id={id}
        aria-label={ariaLabel}
        size={size}
        className="u-flex-1 u-min-w-0"
        showSearch={{
          // Not `optionFilterProp`: that also matches the group's own label, and then lists the
          // whole group whatever its datasources are called.
          filterOption: (input, option) =>
            option !== undefined &&
            !('options' in option) &&
            String(option.label).toLowerCase().includes(input.toLowerCase()),
        }}
        placeholder={placeholder}
        value={value}
        onChange={onChange}
        options={options}
      />
      {ready && selected && (
        <DatasourceFavoriteButton
          name={selected.name}
          favorite={isFavorite(selected.id)}
          onToggle={() => toggleFavorite(selected.id)}
        />
      )}
    </div>
  );
}
