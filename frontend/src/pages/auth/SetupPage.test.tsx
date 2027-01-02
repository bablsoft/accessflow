import { describe, expect, it, vi, beforeEach } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import '@/i18n';
import { useAuthStore } from '@/store/authStore';
import { useSetupStore } from '@/store/setupStore';
import type { GovernancePresetList } from '@/types/api';
import { problemError } from '@/mocks/problemError';

const submitSetup = vi.fn();
const updateSystemSmtp = vi.fn();
const navigate = vi.fn();
const listPresets = vi.fn();
const applyPreset = vi.fn();

vi.mock('@/api/setup', () => ({
  submitSetup: (...args: unknown[]) => submitSetup(...args),
  getSetupStatus: vi.fn(),
}));

vi.mock('@/api/admin', async () => {
  const actual = await vi.importActual<typeof import('@/api/admin')>('@/api/admin');
  return {
    ...actual,
    updateSystemSmtp: (...args: unknown[]) => updateSystemSmtp(...args),
  };
});

vi.mock('@/api/governancePresets', async () => {
  const actual =
    await vi.importActual<typeof import('@/api/governancePresets')>('@/api/governancePresets');
  return {
    ...actual,
    listGovernancePresets: () => listPresets(),
    applyGovernancePreset: (key: unknown) => applyPreset(key),
  };
});

vi.mock('@/api/sqlReview', async () => {
  const actual = await vi.importActual<typeof import('@/api/sqlReview')>('@/api/sqlReview');
  return { ...actual, getSqlReviewRules: vi.fn().mockResolvedValue([]) };
});

vi.mock('react-router-dom', async () => {
  const actual = await vi.importActual<typeof import('react-router-dom')>('react-router-dom');
  return { ...actual, useNavigate: () => navigate };
});

const { SetupPage } = await import('./SetupPage');

function wrap(
  node: ReactNode,
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } }),
) {
  return (
    <QueryClientProvider client={client}>
      <MemoryRouter>{node}</MemoryRouter>
    </QueryClientProvider>
  );
}

const presetList: GovernancePresetList = {
  has_datasources: false,
  presets: [
    {
      key: 'SMALL_TEAM',
      items: [
        {
          item_key: 'policy_auto_approve_reads',
          kind: 'ROUTING_POLICY',
          name: 'Quick start — auto-approve reads',
          status: 'WILL_CREATE',
          routing_policy: { action: 'AUTO_APPROVE', reason: 'Read-only query.' },
        },
      ],
    },
    { key: 'REGULATED', items: [] },
    { key: 'DEV_ONLY', items: [] },
  ],
};

const PRESET_TITLE = 'Start with a governance preset (optional)';
const SMTP_TITLE = 'Configure system SMTP (optional)';

const session = {
  access_token: 'tok',
  expires_in: 900,
  user: {
    id: 'u-1',
    email: 'admin@example.com',
    display_name: 'Ada',
    role: 'ADMIN' as const,
    role_id: null,
    permissions: [],
    auth_provider: 'LOCAL' as const,
    totp_enabled: false,
    platform_admin: false,
    preferred_language: 'en',
  },
};

/** Fills the account step and advances to the domains step. */
async function completeAccountStep(): Promise<void> {
  fireEvent.change(screen.getByLabelText('Organization name'), {
    target: { value: 'Acme Inc.' },
  });
  fireEvent.change(screen.getByLabelText('Email'), {
    target: { value: 'admin@example.com' },
  });
  fireEvent.change(screen.getByLabelText('Password'), {
    target: { value: 'Password123!' },
  });
  fireEvent.change(screen.getByLabelText('Confirm password'), {
    target: { value: 'Password123!' },
  });
  // The AntD arrow icon folds its aria-label into the button's accessible name.
  fireEvent.click(screen.getByRole('button', { name: /Continue/ }));
  await screen.findByText('What will you govern?');
}

/** Creates the admin through the domains step, which lands on the preset step. */
async function reachPresetStep(): Promise<void> {
  await completeAccountStep();
  fireEvent.click(screen.getByRole('button', { name: /Skip — databases only/ }));
  await screen.findByText(PRESET_TITLE);
}

const presetRadio = (name: RegExp) => screen.findByLabelText(name, { selector: 'input' });
const applyButton = () => screen.getByRole('button', { name: /Apply and continue/ });
const skipButton = () => screen.getByRole('button', { name: /Skip for now/ });

describe('SetupPage', () => {
  beforeEach(() => {
    submitSetup.mockReset();
    updateSystemSmtp.mockReset();
    navigate.mockReset();
    listPresets.mockReset();
    applyPreset.mockReset();
    listPresets.mockResolvedValue(presetList);
    applyPreset.mockResolvedValue({ key: 'SMALL_TEAM', items: [] });
    submitSetup.mockResolvedValue(session);
    useAuthStore.setState({ user: null, accessToken: null });
    useSetupStore.setState({ setupRequired: true });
  });

  it('starts on the account step and fires no request while collecting it', async () => {
    render(wrap(<SetupPage />));

    expect(screen.getByText('Create the first admin')).toBeInTheDocument();
    await completeAccountStep();

    // /auth/setup is one-shot, so it must not fire until the domain answer exists.
    expect(submitSetup).not.toHaveBeenCalled();
  });

  it('shows both domain switches off by default with a docs link each', async () => {
    render(wrap(<SetupPage />));
    await completeAccountStep();

    const apis = screen.getByLabelText('Govern outbound API calls');
    const deployments = screen.getByLabelText('Gate CI/CD deployments');
    expect(apis).not.toBeChecked();
    expect(deployments).not.toBeChecked();
    // Distinct accessible names — two identical "Learn more" links read the same out of context.
    expect(
      screen.getByRole('link', { name: 'Learn more about API governance' }),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('link', { name: 'Learn more about deployment governance' }),
    ).toBeInTheDocument();
  });

  it('submits the toggled domains with the account payload', async () => {
    render(wrap(<SetupPage />));
    await completeAccountStep();

    fireEvent.click(screen.getByLabelText('Govern outbound API calls'));
    fireEvent.click(screen.getByRole('button', { name: /^Create admin$/ }));

    await waitFor(() => expect(submitSetup).toHaveBeenCalledTimes(1));
    expect(submitSetup.mock.calls[0]?.[0]).toEqual({
      organization_name: 'Acme Inc.',
      email: 'admin@example.com',
      password: 'Password123!',
      governs_apis: true,
      governs_deployments: false,
    });
    await screen.findByText(PRESET_TITLE);
    expect(useAuthStore.getState().accessToken).toBe('tok');
    expect(useSetupStore.getState().setupRequired).toBe(false);
  });

  it('skipping the domain step still creates the admin with both flags false', async () => {
    render(wrap(<SetupPage />));
    await completeAccountStep();

    fireEvent.click(screen.getByRole('button', { name: /Skip — databases only/ }));

    await waitFor(() => expect(submitSetup).toHaveBeenCalledTimes(1));
    expect(submitSetup.mock.calls[0]?.[0]).toMatchObject({
      governs_apis: false,
      governs_deployments: false,
    });
    await screen.findByText(PRESET_TITLE);
  });

  it('keeps the user on the domain step and surfaces the error when setup fails', async () => {
    submitSetup.mockRejectedValue({
      isAxiosError: true,
      response: {
        status: 409,
        data: { title: 'Setup already completed', status: 409 },
      },
    });
    render(wrap(<SetupPage />));
    await completeAccountStep();

    fireEvent.click(screen.getByRole('button', { name: /^Create admin$/ }));

    await screen.findByRole('alert');
    expect(screen.getByText('What will you govern?')).toBeInTheDocument();
    expect(
      screen.getByRole('button', { name: /Skip — databases only/ }),
    ).toBeEnabled();
  });

  it('going back from the domain step preserves what was typed', async () => {
    render(wrap(<SetupPage />));
    await completeAccountStep();

    fireEvent.click(screen.getByRole('button', { name: /^Back$/ }));

    await screen.findByText('Create the first admin');
    expect(screen.getByLabelText('Organization name')).toHaveValue('Acme Inc.');
    expect(screen.getByLabelText('Email')).toHaveValue('admin@example.com');
    expect(submitSetup).not.toHaveBeenCalled();
  });

  it('offers a way back after a server-side rejection', async () => {
    submitSetup.mockRejectedValue({
      isAxiosError: true,
      response: { status: 409, data: { title: 'Email already exists', status: 409 } },
    });
    render(wrap(<SetupPage />));
    await completeAccountStep();
    fireEvent.click(screen.getByRole('button', { name: /^Create admin$/ }));
    await screen.findByRole('alert');

    // The offending field lives on the account step — the user must be able to reach it.
    fireEvent.click(screen.getByRole('button', { name: /^Back$/ }));

    await screen.findByText('Create the first admin');
    expect(screen.getByLabelText('Email')).toHaveValue('admin@example.com');
  });

  it('skipping SMTP lands on /queries', async () => {
    render(wrap(<SetupPage />));
    await reachPresetStep();
    fireEvent.click(skipButton());
    await screen.findByText(SMTP_TITLE);

    fireEvent.click(skipButton());

    expect(navigate).toHaveBeenCalledWith('/queries');
    expect(updateSystemSmtp).not.toHaveBeenCalled();
  });

  describe('governance preset step (#1437)', () => {
    it('does not ask for the presets before the admin exists', async () => {
      render(wrap(<SetupPage />));
      await completeAccountStep();
      expect(listPresets).not.toHaveBeenCalled();
    });

    it('preselects nothing, and offers Apply only once a preset is chosen', async () => {
      render(wrap(<SetupPage />));
      await reachPresetStep();

      const smallTeam = await presetRadio(/^Small team/);
      expect(smallTeam).not.toBeChecked();
      expect(await presetRadio(/^Regulated/)).not.toBeChecked();
      expect(await presetRadio(/^Development only/)).not.toBeChecked();
      expect(applyButton()).toBeDisabled();
      expect(screen.queryByText('Quick start — auto-approve reads')).toBeNull();
      expect(screen.getByText(/No AI provider is needed/)).toBeInTheDocument();

      fireEvent.click(smallTeam);

      expect(screen.getByText('Quick start — auto-approve reads')).toBeInTheDocument();
      expect(screen.getByText('Will be created')).toBeInTheDocument();
      expect(applyButton()).toBeEnabled();
    });

    it('skipping reaches SMTP without applying anything', async () => {
      render(wrap(<SetupPage />));
      await reachPresetStep();
      fireEvent.click(skipButton());
      await screen.findByText(SMTP_TITLE);
      expect(applyPreset).not.toHaveBeenCalled();
    });

    it('applying reaches SMTP and refreshes the setup checklist', async () => {
      const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const invalidate = vi.spyOn(client, 'invalidateQueries');
      render(wrap(<SetupPage />, client));
      await reachPresetStep();
      fireEvent.click(await presetRadio(/^Small team/));
      fireEvent.click(applyButton());

      await screen.findByText(SMTP_TITLE);
      expect(applyPreset.mock.calls).toEqual([['SMALL_TEAM']]);
      expect(invalidate).toHaveBeenCalledWith({ queryKey: ['setupProgress'] });
    });

    it('a failed apply stays on the step, and both retry and skip still work', async () => {
      applyPreset.mockRejectedValueOnce({
        isAxiosError: true,
        // Shaped like the backend's: the title is only the HTTP reason phrase.
        response: {
          status: 409,
          data: { title: 'Conflict', detail: 'Preset broke', traceId: 'trace-1437' },
        },
      });
      render(wrap(<SetupPage />));
      await reachPresetStep();
      fireEvent.click(await presetRadio(/^Small team/));
      fireEvent.click(applyButton());

      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent('Could not apply the preset');
      expect(alert).toHaveTextContent('Preset broke');
      expect(alert).toHaveTextContent('trace-1437');
      expect(screen.getByText(PRESET_TITLE)).toBeInTheDocument();
      await waitFor(() => expect(applyButton()).toBeEnabled());
      expect(skipButton()).toBeEnabled();
      // Whatever a lost response did create has to show up as skipped.
      await waitFor(() => expect(listPresets).toHaveBeenCalledTimes(2));

      fireEvent.click(applyButton());
      await screen.findByText(SMTP_TITLE);
      expect(screen.queryByText('Preset broke')).toBeNull();
    });

    it('locks the step while an apply is running', async () => {
      let finish: (value: unknown) => void = () => undefined;
      applyPreset.mockReturnValueOnce(new Promise((resolve) => (finish = resolve)));
      render(wrap(<SetupPage />));
      await reachPresetStep();
      fireEvent.click(await presetRadio(/^Small team/));
      fireEvent.click(applyButton());

      await waitFor(() => expect(skipButton()).toBeDisabled());
      expect(await presetRadio(/^Regulated/)).toBeDisabled();

      finish({ key: 'SMALL_TEAM', items: [] });
      await screen.findByText(SMTP_TITLE);
      expect(applyPreset).toHaveBeenCalledTimes(1);
    });

    it('skipping after a failed apply clears the error', async () => {
      applyPreset.mockRejectedValueOnce(problemError('Preset broke'));
      render(wrap(<SetupPage />));
      await reachPresetStep();
      fireEvent.click(await presetRadio(/^Small team/));
      fireEvent.click(applyButton());
      await screen.findByText('Preset broke');

      fireEvent.click(skipButton());
      await screen.findByText(SMTP_TITLE);
      expect(screen.queryByText('Preset broke')).toBeNull();
    });

    it('a list that cannot be loaded offers Retry and never blocks Skip', async () => {
      listPresets.mockRejectedValueOnce(problemError('No presets for you'));
      render(wrap(<SetupPage />));
      await reachPresetStep();

      await screen.findByText('Could not load the governance presets');
      expect(screen.getByText('No presets for you')).toBeInTheDocument();
      expect(applyButton()).toBeDisabled();
      expect(skipButton()).toBeEnabled();

      fireEvent.click(screen.getByRole('button', { name: /Retry/ }));
      expect(await presetRadio(/^Small team/)).toBeInTheDocument();

      fireEvent.click(skipButton());
      await screen.findByText(SMTP_TITLE);
    });
  });
});
