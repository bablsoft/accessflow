import { Button } from 'antd';
import { StarFilled, StarOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

interface DatasourceFavoriteButtonProps {
  /** The datasource the star is for, said in its accessible name. */
  name: string;
  favorite: boolean;
  onToggle: () => void;
  className?: string;
}

/** The star that marks a datasource as a favourite (#1499). Render it only once they are known. */
export function DatasourceFavoriteButton({
  name,
  favorite,
  onToggle,
  className,
}: DatasourceFavoriteButtonProps) {
  const { t } = useTranslation();
  return (
    <Button
      type="text"
      size="small"
      className={className}
      icon={favorite ? <StarFilled className="u-fg-accent" /> : <StarOutlined />}
      aria-pressed={favorite}
      aria-label={t(favorite ? 'datasources.favorites.remove' : 'datasources.favorites.add', {
        name,
      })}
      data-testid="datasource-favorite-toggle"
      onClick={onToggle}
    />
  );
}
