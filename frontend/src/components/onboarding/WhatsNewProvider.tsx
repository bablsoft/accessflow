import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { Button, Drawer } from 'antd';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { useTour } from '@/components/tour/useTour';
import { CHANGELOG_URL } from '@/config/docs';
import { APP_VERSION } from '@/config/version';
import { whatsNewTextKey, type WhatsNewItem } from '@/config/whatsNew';
import { useWhatsNew } from '@/hooks/useWhatsNew';
import { useAuthStore } from '@/store/authStore';
import { visibleNavItem } from '@/utils/personas';
import { parseVersion } from '@/utils/semver';
import { WhatsNewContext } from './whatsNewContext';
import './whats-new.css';

/** The public changelog has one section per minor release; a patch is a line in it. */
function changelogUrl(): string {
  const running = parseVersion(APP_VERSION);
  return running ? `${CHANGELOG_URL}#v${running[0]}-${running[1]}-0` : CHANGELOG_URL;
}

function PanelItem({ version, item, onOpen }: {
  version: string;
  item: WhatsNewItem;
  onOpen: (to: string) => void;
}) {
  const { t } = useTranslation();
  const user = useAuthStore((s) => s.user);
  const page = user && item.navId ? visibleNavItem(user, t, item.navId) : undefined;
  const key = whatsNewTextKey(version, item.id);
  return (
    <li>
      <h3>{t(`${key}.title`)}</h3>
      <p>{t(`${key}.body`)}</p>
      {page && (
        <Button size="small" onClick={() => onOpen(page.to)}>
          {t('whats_new.open_item', { page: page.label })}
        </Button>
      )}
    </li>
  );
}

/**
 * Holds the news of the running release (#1473) and the panel that lists it. Mounted once, around
 * the signed-in shell. Like a tour, the panel opens from a click and from nothing else.
 */
export function WhatsNewProvider({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const { unseen, releases, ready, markSeen } = useWhatsNew();
  const { closeTour } = useTour();

  // The page it was opened on. Done while rendering, so that Back closes it and never reopens it.
  const [openOn, setOpenOn] = useState<string | null>(null);
  // Closed by going to another page, which gets the focus (`RouteAnnouncer`), not the opener.
  const [left, setLeft] = useState(false);
  if (openOn !== null && openOn !== pathname) {
    setOpenOn(null);
    setLeft(true);
  }

  const isOpen = openOn !== null;
  // Opened before the preferences were read: the list and what is stored come later.
  const early = useRef(false);

  const openWhatsNew = useCallback(() => {
    // A tour may still be waiting for its page, and would open over the panel.
    closeTour();
    setOpenOn(pathname);
    setLeft(false);
    early.current = !ready;
    markSeen();
  }, [closeTour, pathname, ready, markSeen]);

  useEffect(() => {
    if (!isOpen || !ready || !early.current) return;
    early.current = false;
    markSeen();
  }, [isOpen, ready, markSeen]);

  const openPage = (to: string) => {
    setOpenOn(null);
    setLeft(true);
    void navigate(to);
  };

  // The button that opened it is gone when it was on the card, which hides once the news is seen.
  const onOpenChange = (open: boolean) => {
    if (!open && document.activeElement === document.body) {
      document.getElementById('main-content')?.focus();
    }
  };

  const value = useMemo(
    () => ({ unseen, releases, markSeen, openWhatsNew }),
    [unseen, releases, markSeen, openWhatsNew],
  );

  return (
    <WhatsNewContext.Provider value={value}>
      {children}
      <Drawer
        open={isOpen}
        onClose={() => setOpenOn(null)}
        afterOpenChange={onOpenChange}
        focusable={{ focusTriggerAfterClose: !left }}
        placement="right"
        title={t('whats_new.drawer_title')}
        destroyOnHidden
        footer={
          <a href={changelogUrl()} target="_blank" rel="noopener noreferrer">
            {t('whats_new.full_changelog')}
          </a>
        }
      >
        {ready && releases.length === 0 && <p className="af-whats-new-empty">{t('whats_new.empty')}</p>}
        {releases.map(({ version, items }) => (
          <section key={version} className="af-whats-new-release">
            <h2>{t('whats_new.card_title', { version })}</h2>
            {/* Safari drops the list role from a list without markers. */}
            <ul className="af-whats-new-list" role="list">
              {items.map((item) => (
                <PanelItem key={item.id} version={version} item={item} onOpen={openPage} />
              ))}
            </ul>
          </section>
        ))}
      </Drawer>
    </WhatsNewContext.Provider>
  );
}
