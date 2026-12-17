-- #1423: network zones get their own permission instead of riding on SSO_CONFIGURE. Seeds it for
-- the ADMIN system role, mirroring core.api.SystemRolePermissions (ADMIN holds every catalog value);
-- role_permissions.permission is VARCHAR, so the new value needs no DDL.

INSERT INTO role_permissions (role_id, permission) VALUES
    ('c0000000-0000-0000-0000-000000000001', 'NETWORK_ZONE_MANAGE')
ON CONFLICT (role_id, permission) DO NOTHING;
