import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { whatsNewTextKey } from '@/config/whatsNew';
import { useGettingStarted } from '@/hooks/useGettingStarted';
import { useWhatsNewPanel } from './whatsNewContext';
import './getting-started-card.css';
import './whats-new.css';

const MAX_ITEMS = 3;

/**
 * Announces the newest release this user has not seen (#1473), in the place of the welcome card and
 * never together with it. It is part of the page and never covers it.
 */
export function WhatsNewCard() {
  const { t } = useTranslation();
  const { unseen, markSeen, openWhatsNew } = useWhatsNewPanel();
  // The welcome card is on the same page and fetches what this asks for.
  const welcome = useGettingStarted({ fetch: false });
  const [release] = unseen;

  if (!release || !welcome.checked || welcome.visible) return null;

  const title = t('whats_new.card_title', { version: release.version });
  return (
    <section className="af-getting-started" aria-label={title}>
      <header className="af-getting-started-header">
        <h2 className="af-getting-started-title">{title}</h2>
        <div className="af-getting-started-actions">
          <Button size="small" onClick={openWhatsNew}>
            {t('whats_new.see_all')}
          </Button>
          <Button
            size="small"
            type="text"
            onClick={() => {
              markSeen();
              // The card goes, and this button with it.
              document.getElementById('main-content')?.focus();
            }}
          >
            {t('whats_new.got_it')}
          </Button>
        </div>
      </header>
      {/* Safari drops the list role from a list without markers. */}
      <ul className="af-whats-new-list" role="list">
        {release.items.slice(0, MAX_ITEMS).map(({ id }) => {
          const key = whatsNewTextKey(release.version, id);
          return (
            <li key={id}>
              <h3>{t(`${key}.title`)}</h3>
              <p>{t(`${key}.body`)}</p>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
