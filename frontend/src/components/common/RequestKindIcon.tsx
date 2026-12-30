import type { ComponentType } from 'react';
import {
  ApiOutlined,
  BlockOutlined,
  ConsoleSqlOutlined,
  KeyOutlined,
  RocketOutlined,
} from '@ant-design/icons';
import type { MyRequestKind } from '@/utils/myRequests';

const ICONS: Record<MyRequestKind, ComponentType<{ title?: string; 'aria-label'?: string; 'aria-hidden'?: boolean }>> = {
  query: ConsoleSqlOutlined,
  api: ApiOutlined,
  deployment: RocketOutlined,
  group: BlockOutlined,
  access: KeyOutlined,
};

interface RequestKindIconProps {
  kind: MyRequestKind;
  /** The kind in words, for an icon that stands alone. Omit it beside text that names the kind. */
  label?: string;
}

/** The icon of one of the five request kinds a user can submit. */
export function RequestKindIcon({ kind, label }: RequestKindIconProps) {
  const Icon = ICONS[kind];
  return label ? <Icon title={label} aria-label={label} /> : <Icon aria-hidden />;
}
