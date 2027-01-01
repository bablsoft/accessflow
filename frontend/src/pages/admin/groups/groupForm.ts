import type { CreateUserGroupInput } from '@/types/api';

export interface GroupFormValues {
  name: string;
  description?: string;
  default_for_new_users?: boolean;
}

export function toGroupInput(values: GroupFormValues): CreateUserGroupInput {
  return {
    name: values.name,
    description: values.description?.trim() ? values.description : null,
    default_for_new_users: values.default_for_new_users ?? false,
  };
}
