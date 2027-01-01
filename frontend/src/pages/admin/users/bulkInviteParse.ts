import type {
  BulkInviteInput,
  BulkInviteRowInput,
  RoleSummary,
  UserGroup,
} from '@/types/api';

/** What `POST /admin/users/invitations/bulk` takes. */
export const MAX_INVITE_ROWS = 100;
export const MAX_INVITE_GROUPS = 20;
const MAX_LENGTH = 255;

/** The rule behind Ant Design's `type: 'email'`, which the single invite form uses. */
const EMAIL_PATTERN =
  /^(([^<>()[\]\\.,;:\s@"]+(\.[^<>()[\]\\.,;:\s@"]+)*)|(".+"))@((\[[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}])|(([a-zA-Z\-0-9\u00A0-\uD7FF\uF900-\uFDCF\uFDF0-\uFFEF]+\.)+[a-zA-Z\u00A0-\uD7FF\uF900-\uFDCF\uFDF0-\uFFEF]{2,}))$/;

export const isInviteEmail = (value: string): boolean =>
  value.length <= MAX_LENGTH && EMAIL_PATTERN.test(value);

/** One person as typed or as read from the file, before anything is checked. */
export interface RawInviteRow {
  key: number;
  email: string;
  displayName: string;
  /** A role name; empty keeps the role of the batch. */
  role: string;
  /** Group names; empty keeps the groups of the batch. */
  groups: string[];
  /** The line has a value that belongs to no column. */
  extraCells?: boolean;
}

export type InviteProblem =
  | 'invalid_email'
  | 'duplicate'
  | 'unknown_role'
  | 'unknown_group'
  | 'groups_not_allowed'
  | 'name_too_long'
  | 'too_many_groups'
  | 'column_mismatch';

export type InviteGroup = Pick<UserGroup, 'id' | 'name'>;

interface InviteRowValues {
  key: number;
  email: string;
  displayName: string;
  /** What to show: the resolved role name, or the unknown one from the file. */
  roleName: string;
  groupNames: string[];
}

export interface ReadyInviteRow extends InviteRowValues {
  state: 'ready';
  roleId: string;
  groupIds: string[];
}

export interface InvalidInviteRow extends InviteRowValues {
  state: 'invalid';
  problem: InviteProblem;
  /** The names that were not found. */
  detail?: string;
}

export type ResolvedInviteRow = ReadyInviteRow | InvalidInviteRow;

/** The role and groups of every row that does not name its own. */
export interface InviteBatch {
  roleId: string;
  groupIds: string[];
}

/**
 * Text copied from another app may carry zero-width and direction marks. They cannot be seen, and
 * would make two spellings of one address look different only to the computer.
 */
const cleanEmail = (value: string) => value.replace(/\p{Cf}/gu, '').trim();

const unquote = (value: string) => value.trim().replace(/^"(.*)"$/, '$1').trim();

/**
 * Reads a pasted list: addresses separated by a new line, comma, semicolon or white space, each
 * optionally written as `Name <address>` or `"Name, with a comma" <address>`.
 */
export function parsePastedEmails(text: string): RawInviteRow[] {
  const rows: RawInviteRow[] = [];
  const add = (email: string, displayName = '') =>
    rows.push({ key: rows.length, email, displayName, role: '', groups: [] });
  const addBare = (value: string) =>
    value
      .split(/\s+/)
      .map((word) => unquote(cleanEmail(word)))
      .filter(Boolean)
      .forEach((word) => add(word));

  // An unmatched quote is an ordinary character, so it cannot swallow the rest of the list.
  for (const [entry] of text.matchAll(/(?:"[^"\r\n]*"|<[^<>\r\n]*>|[^\r\n,;])+/g)) {
    let from = 0;
    for (;;) {
      const open = entry.indexOf('<', from);
      const close = open < 0 ? -1 : entry.indexOf('>', open);
      if (close < 0) break;
      const email = cleanEmail(entry.slice(open + 1, close));
      const before = entry.slice(from, open).trim();
      if (/^"[^"]*"$/.test(before)) {
        add(email, unquote(before));
      } else {
        // `a@x.io Bob <b@x.io>` is two people: what stands before the name has an address.
        const words = before.split(/\s+/).filter(Boolean);
        const nameFrom = words.findLastIndex((word) => word.includes('@')) + 1;
        addBare(
          words
            .slice(0, nameFrom)
            .filter((word) => word.toLowerCase() !== email.toLowerCase())
            .join(' '),
        );
        add(email, words.slice(nameFrom).join(' '));
      }
      from = close + 1;
    }
    addBare(entry.slice(from));
  }
  return rows;
}

const CSV_COLUMNS = ['email', 'display_name', 'role', 'groups'] as const;
type CsvColumn = (typeof CSV_COLUMNS)[number];

export type InviteCsvError =
  | 'empty'
  | 'missing_email'
  | 'duplicate_column'
  | 'unclosed_quote'
  | 'not_utf8';

export type InviteCsv =
  | { ok: true; rows: RawInviteRow[]; unknownColumns: string[] }
  | { ok: false; error: InviteCsvError; column?: string };

const BYTE_ORDER_MARK = 0xfeff;
/** What decoding puts in place of a byte that is not UTF-8. */
const REPLACEMENT_CHARACTER = String.fromCharCode(0xfffd);

/** Splits CSV text into records (RFC 4180 quoting); null when a quoted value never ends. */
function readRecords(text: string, delimiter: string): string[][] | null {
  const records: string[][] = [];
  let record: string[] = [];
  let cell = '';
  let quoted = false;
  const endCell = () => {
    record.push(cell.trim());
    cell = '';
  };
  const endRecord = () => {
    endCell();
    // Excel writes a cleared row as nothing but delimiters.
    if (record.some(Boolean)) records.push(record);
    record = [];
  };
  for (let i = 0; i < text.length; i += 1) {
    const char = text[i]!;
    if (quoted) {
      if (char !== '"') cell += char;
      else if (text[i + 1] === '"') {
        cell += '"';
        i += 1;
      } else quoted = false;
    } else if (char === '"' && cell.trim() === '') {
      cell = '';
      quoted = true;
    } else if (char === delimiter) endCell();
    else if (char === '\n' || char === '\r') endRecord();
    else cell += char;
  }
  if (quoted) return null;
  endRecord();
  return records;
}

/** Excel writes `;` instead of `,` where the comma is the decimal separator. */
function detectDelimiter(text: string): string {
  const header = text.trimStart().split(/[\r\n]/, 1)[0]!;
  return header.split(';').length > header.split(',').length ? ';' : ',';
}

/**
 * Reads a CSV file with a header row: `email` (required), `display_name`, `role` and `groups`,
 * where `|` separates several groups. Any other column is reported in `unknownColumns`.
 */
export function parseInviteCsv(source: string): InviteCsv {
  const text = source.charCodeAt(0) === BYTE_ORDER_MARK ? source.slice(1) : source;
  if (text.includes(REPLACEMENT_CHARACTER)) return { ok: false, error: 'not_utf8' };
  const records = readRecords(text, detectDelimiter(text));
  if (!records) return { ok: false, error: 'unclosed_quote' };
  const [header, ...body] = records;
  if (!header) return { ok: false, error: 'empty' };

  const names = header.map((name) => name.toLowerCase());
  const repeated = names.find((name, i) => name !== '' && names.indexOf(name) !== i);
  if (repeated) return { ok: false, error: 'duplicate_column', column: repeated };
  if (!names.includes('email')) return { ok: false, error: 'missing_email' };
  if (body.length === 0) return { ok: false, error: 'empty' };

  const cellOf = (record: string[], column: CsvColumn) => record[names.indexOf(column)] ?? '';
  return {
    ok: true,
    unknownColumns: header.filter(
      (name, i) => name !== '' && !CSV_COLUMNS.some((column) => column === names[i]),
    ),
    rows: body.map((record, key) => ({
      key,
      email: cellOf(record, 'email'),
      displayName: cellOf(record, 'display_name'),
      role: cellOf(record, 'role'),
      groups: cellOf(record, 'groups')
        .split('|')
        .map((name) => name.trim())
        .filter(Boolean),
      extraCells: record.some((cell, i) => cell !== '' && !names[i]),
    })),
  };
}

const byName = <T extends { name: string }>(items: readonly T[]) =>
  new Map(items.map((item) => [item.name.toLowerCase(), item]));

/**
 * Checks every row and turns role and group names into ids. A preview only: the server checks
 * each row again and its answer is the one that counts.
 */
export function resolveInviteRows(
  rows: readonly RawInviteRow[],
  batch: InviteBatch,
  roles: readonly Pick<RoleSummary, 'id' | 'name'>[],
  groups: readonly InviteGroup[],
  canManageGroups: boolean,
): ResolvedInviteRow[] {
  const rolesByName = byName(roles);
  const groupsByName = byName(groups);
  const batchRole = roles.find((role) => role.id === batch.roleId);
  const batchGroups = groups.filter((group) => batch.groupIds.includes(group.id));
  const readyEmails = new Set<string>();

  return rows.map((row) => {
    const email = cleanEmail(row.email);
    const displayName = row.displayName.trim();
    const role = row.role ? rolesByName.get(row.role.toLowerCase()) : batchRole;
    const found = row.groups.map((name) => groupsByName.get(name.toLowerCase()));
    const ownGroups = [...new Set(found.filter((group) => group !== undefined))];
    const rowGroups = row.groups.length > 0 ? ownGroups : batchGroups;
    const unknownGroups = row.groups.filter((_name, i) => !found[i]);

    const invalid = (problem: InviteProblem, detail?: string): InvalidInviteRow => ({
      key: row.key,
      email,
      displayName,
      roleName: role?.name ?? row.role,
      groupNames: row.groups.length > 0 ? row.groups : batchGroups.map((group) => group.name),
      state: 'invalid',
      problem,
      ...(detail ? { detail } : {}),
    });

    // First, because the other values may have slipped into the wrong column.
    if (row.extraCells) return invalid('column_mismatch');
    if (!isInviteEmail(email)) return invalid('invalid_email');
    // The server refuses the whole batch for a name or a group list that is too long.
    if (displayName.length > MAX_LENGTH) return invalid('name_too_long');
    if (!role) return invalid('unknown_role', row.role);
    if (row.groups.length > 0 && !canManageGroups) return invalid('groups_not_allowed');
    if (unknownGroups.length > 0) return invalid('unknown_group', unknownGroups.join(', '));
    if (rowGroups.length > MAX_INVITE_GROUPS) return invalid('too_many_groups');
    // Compared with ready rows only, so that a row with a problem does not hide a good one.
    if (readyEmails.has(email.toLowerCase())) return invalid('duplicate');
    readyEmails.add(email.toLowerCase());
    return {
      key: row.key,
      email,
      displayName,
      roleName: role.name,
      groupNames: rowGroups.map((group) => group.name),
      state: 'ready',
      roleId: role.id,
      groupIds: rowGroups.map((group) => group.id),
    };
  });
}

const sameIds = (a: readonly string[], b: readonly string[]) =>
  a.length === b.length && a.every((id) => b.includes(id));

/** The request body. A row names its role or groups only where they differ from the batch. */
export function toBulkInviteInput(
  rows: readonly ReadyInviteRow[],
  batch: InviteBatch,
): BulkInviteInput {
  return {
    role_id: batch.roleId,
    ...(batch.groupIds.length > 0 ? { group_ids: batch.groupIds } : {}),
    invitations: rows.map((row): BulkInviteRowInput => ({
      email: row.email,
      ...(row.displayName ? { display_name: row.displayName } : {}),
      ...(row.roleId === batch.roleId ? {} : { role_id: row.roleId }),
      ...(sameIds(row.groupIds, batch.groupIds) ? {} : { group_ids: row.groupIds }),
    })),
  };
}

/** The header row and one example, for the admin to fill in. */
export const inviteCsvTemplate = (): string =>
  `${CSV_COLUMNS.join(',')}\r\nname@example.com,Full Name,ANALYST,\r\n`;
