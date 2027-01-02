import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { App as AntdApp } from 'antd';
import '@/i18n';
import { newComposition } from '@/utils/apiRequestComposition';
import type { ApiAuthoringValue } from './useApiAuthoring';
import { problemError } from '@/mocks/problemError';

const { createApiCallTemplate } = vi.hoisted(() => ({ createApiCallTemplate: vi.fn() }));
vi.mock('@/api/apiCallTemplates', async () => {
  const actual = await vi.importActual<typeof import('@/api/apiCallTemplates')>('@/api/apiCallTemplates');
  return { ...actual, createApiCallTemplate };
});

const { SaveApiCallTemplateModal } = await import('./SaveApiCallTemplateModal');

const value: ApiAuthoringValue = {
  operationId: 'listUsers',
  verb: 'GET',
  requestPath: '/users',
  composition: {
    ...newComposition(),
    headers: [{ key: 'X-Tenant', value: 'acme' }],
    variableOverrides: [{ key: 'nonce', value: 'secret' }],
  },
};
const connector = { id: 'c-1', name: 'Petstore' };

function renderModal(props: Partial<Parameters<typeof SaveApiCallTemplateModal>[0]> = {}) {
  const onClose = vi.fn();
  const client = new QueryClient();
  render(
    <QueryClientProvider client={client}>
      <AntdApp>
        <SaveApiCallTemplateModal open onClose={onClose} connector={connector} value={value} {...props} />
      </AntdApp>
    </QueryClientProvider>,
  );
  return onClose;
}

const typeName = (name: string) =>
  fireEvent.change(screen.getByLabelText('Name'), { target: { value: name } });

describe('SaveApiCallTemplateModal (#981)', () => {
  beforeEach(() => {
    createApiCallTemplate.mockReset().mockResolvedValue({ id: 't-1' });
  });

  it('saves the call with the pinned connector and without variable overrides', async () => {
    const onClose = renderModal();
    typeName('  List users ');
    fireEvent.click(screen.getByText('Save'));

    await waitFor(() => expect(createApiCallTemplate).toHaveBeenCalledTimes(1));
    const input = createApiCallTemplate.mock.calls[0]![0] as Record<string, unknown>;
    expect(input).toMatchObject({
      name: 'List users',
      visibility: 'PRIVATE',
      tags: [],
      connector_id: 'c-1',
      operation_id: 'listUsers',
      verb: 'GET',
      request_path: '/users',
      request_headers: { 'X-Tenant': 'acme' },
    });
    // The server answers 400 to a template that carries them.
    expect(input).not.toHaveProperty('variable_overrides');
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });

  it('drops the operation together with the connector when it is not pinned', async () => {
    renderModal();
    typeName('Any connector');
    fireEvent.click(screen.getByLabelText(/Keep the connector/));
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() => expect(createApiCallTemplate).toHaveBeenCalled());
    expect(createApiCallTemplate.mock.calls[0]![0]).toMatchObject({
      connector_id: null,
      operation_id: null,
    });
  });

  it('offers no pin without a connector', async () => {
    renderModal({ connector: null });
    expect(screen.queryByLabelText(/Keep the connector/)).toBeNull();
    typeName('Free-form');
    fireEvent.click(screen.getByText('Save'));
    await waitFor(() => expect(createApiCallTemplate).toHaveBeenCalled());
    expect(createApiCallTemplate.mock.calls[0]![0]).toMatchObject({ connector_id: null });
  });

  it('refuses a blank name', async () => {
    renderModal();
    typeName('   ');
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText('Enter a name')).toBeInTheDocument();
    expect(createApiCallTemplate).not.toHaveBeenCalled();
  });

  it('refuses a tag that is too long', async () => {
    renderModal();
    typeName('Tagged');
    const tags = screen.getByLabelText('Tags');
    fireEvent.change(tags, { target: { value: 'x'.repeat(33) } });
    fireEvent.keyDown(tags, { key: 'Enter', keyCode: 13 });
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText('A tag may have at most 32 characters')).toBeInTheDocument();
    expect(createApiCallTemplate).not.toHaveBeenCalled();
  });

  it('warns that headers and the body are stored as typed', () => {
    renderModal();
    expect(screen.getByText(/Do not save a token or a password/)).toBeInTheDocument();
  });

  it('keeps the dialog open and shows the error when saving fails', async () => {
    createApiCallTemplate.mockRejectedValue(problemError('Name already used'));
    const onClose = renderModal();
    typeName('Duplicate');
    fireEvent.click(screen.getByText('Save'));
    expect(await screen.findByText('Name already used')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('asks before discarding typed input', async () => {
    const onClose = renderModal();
    typeName('Half done');
    fireEvent.click(screen.getByText('Cancel'));
    expect(await screen.findByText(/What you typed here has not been saved/)).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
    fireEvent.click(screen.getByText('Discard changes'));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });
});
