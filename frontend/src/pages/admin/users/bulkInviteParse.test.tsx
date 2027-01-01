import { describe, expect, it } from 'vitest';
import { act, render } from '@testing-library/react';
import { Form, Input, type FormInstance } from 'antd';
import {
  MAX_INVITE_ROWS,
  inviteCsvTemplate,
  isInviteEmail,
  parseInviteCsv,
  parsePastedEmails,
  resolveInviteRows,
  toBulkInviteInput,
  type RawInviteRow,
  type ReadyInviteRow,
} from './bulkInviteParse';

const roles = [
  { id: 'r-analyst', name: 'ANALYST' },
  { id: 'r-dba', name: 'Lead DBA' },
];
const groups = [
  { id: 'g-1', name: 'Billing' },
  { id: 'g-2', name: 'Support' },
];
const batch = { roleId: 'r-analyst', groupIds: ['g-1'] };

const raw = (email: string, over: Partial<RawInviteRow> = {}): RawInviteRow => ({
  key: 0,
  email,
  displayName: '',
  role: '',
  groups: [],
  ...over,
});
const resolve = (rows: RawInviteRow[], canManageGroups = true) =>
  resolveInviteRows(rows, batch, roles, groups, canManageGroups);
const problemOf = (row: RawInviteRow, canManageGroups = true) => {
  const [resolved] = resolve([row], canManageGroups);
  return resolved?.state === 'invalid' ? [resolved.problem, resolved.detail] : 'ready';
};
const pasted = (text: string) =>
  parsePastedEmails(text).map((row) => [row.email, row.displayName]);
const csv = (text: string) => {
  const parsed = parseInviteCsv(text);
  if (!parsed.ok) throw new Error(parsed.error);
  return parsed;
};

describe('parsePastedEmails', () => {
  it.each(['\n', '\r\n', ',', ';', ' ', '\t', ', ', ';\n'])('splits on %j', (separator) => {
    expect(pasted(`a@x.io${separator}b@x.io`)).toEqual([
      ['a@x.io', ''],
      ['b@x.io', ''],
    ]);
  });

  it('takes the name in front of an address in angle brackets', () => {
    expect(pasted('Ann Lee <ann@x.io>, <bob@x.io>')).toEqual([
      ['ann@x.io', 'Ann Lee'],
      ['bob@x.io', ''],
    ]);
  });

  it('keeps a comma inside a quoted name', () => {
    expect(pasted('"Lee, Ann" <ann@x.io>; "bob@x.io" <bob@x.io>')).toEqual([
      ['ann@x.io', 'Lee, Ann'],
      ['bob@x.io', 'bob@x.io'],
    ]);
  });

  it('separates people who stand on one line with only spaces between them', () => {
    expect(pasted('a@x.io Ann Lee <ann@x.io> Bob <bob@x.io> c@x.io')).toEqual([
      ['a@x.io', ''],
      ['ann@x.io', 'Ann Lee'],
      ['bob@x.io', 'Bob'],
      ['c@x.io', ''],
    ]);
  });

  it('does not count an address repeated as its own name twice', () => {
    expect(pasted('Ann@x.io <ann@x.io>')).toEqual([['ann@x.io', '']]);
  });

  it('does not let an unmatched quote or bracket swallow the next lines', () => {
    expect(pasted('"Ann\na@x.io\nBob <b@x.io\nc@x.io').map(([email]) => email)).toEqual([
      '"Ann',
      'a@x.io',
      'Bob',
      '<b@x.io',
      'c@x.io',
    ]);
  });

  it('drops the quotes around a plain address', () => {
    expect(pasted('"a@x.io","b@x.io"').map(([email]) => email)).toEqual(['a@x.io', 'b@x.io']);
  });

  it('does not hide an address between a quoted name and the next person', () => {
    expect(pasted('"Ann" ann@x.io Bob <bob@x.io>')).toEqual([
      ['Ann', ''],
      ['ann@x.io', ''],
      ['bob@x.io', 'Bob'],
    ]);
  });

  it('removes characters that cannot be seen from addresses', () => {
    const [space, left, pop] = [0x200b, 0x202a, 0x202c].map((code) => String.fromCharCode(code));
    expect(pasted(`${space}a@x.io, ${left}b@x.io${pop}, Cy <c@x.io${space}>, ${space}`)).toEqual([
      ['a@x.io', ''],
      ['b@x.io', ''],
      ['c@x.io', 'Cy'],
    ]);
    expect(resolve([raw('a@x.io'), raw(`a@x.io${space}`)])[1]).toMatchObject({
      email: 'a@x.io',
      problem: 'duplicate',
    });
  });

  it('reads nothing from blank text and numbers the rows', () => {
    expect(parsePastedEmails(' \n , ; ')).toEqual([]);
    expect(parsePastedEmails('a@x.io b@x.io').map((row) => row.key)).toEqual([0, 1]);
  });
});

describe('parseInviteCsv', () => {
  it('reads the four columns in any order and letter case', () => {
    expect(csv('ROLE,Email,groups,Display_Name\nDBA,a@x.io,Billing | Support,Ann\n').rows).toEqual([
      {
        key: 0,
        email: 'a@x.io',
        displayName: 'Ann',
        role: 'DBA',
        groups: ['Billing', 'Support'],
        extraCells: false,
      },
    ]);
  });

  it('reads quoted values with commas, quotes and line breaks', () => {
    const { rows } = csv('email,display_name\r\na@x.io,"Lee, ""Ann"""\r\nb@x.io,"Bob\nRay"\r\n');
    expect(rows.map((row) => row.displayName)).toEqual(['Lee, "Ann"', 'Bob\nRay']);
  });

  it('keeps a quote in the middle of a value', () => {
    expect(csv('email,display_name\na@x.io,Ann "A" Lee').rows[0]?.displayName).toBe('Ann "A" Lee');
  });

  it('detects the semicolon from the header line only', () => {
    const { rows } = csv('\nemail;display_name\na@x.io;Lee, Ann\n');
    expect(rows[0]).toMatchObject({ email: 'a@x.io', displayName: 'Lee, Ann' });
  });

  it('drops a byte order mark', () => {
    expect(csv(`${String.fromCharCode(0xfeff)}email\na@x.io`).rows[0]?.email).toBe('a@x.io');
  });

  it('skips blank lines, and treats a short line as empty cells', () => {
    const { rows } = csv('email,display_name,role\n\n,,\na@x.io\n');
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ displayName: '', role: '', groups: [] });
  });

  it('reports a column it does not know', () => {
    expect(csv('email,Team,\na@x.io,Billing,').unknownColumns).toEqual(['Team']);
  });

  it('marks a line with more values than the header', () => {
    const { rows } = csv('email,display_name\na@x.io,Lee, Ann\nb@x.io,Bob,\n');
    expect(rows.map((row) => row.extraCells)).toEqual([true, false]);
  });

  it.each([
    ['', { error: 'empty' }],
    ['email,role\n', { error: 'empty' }],
    ['mail,role\na@x.io,ANALYST', { error: 'missing_email' }],
    ['email,role,Role\na@x.io,A,B', { error: 'duplicate_column', column: 'role' }],
    ['email\n"a@x.io\nb@x.io', { error: 'unclosed_quote' }],
    [`email,display_name\na@x.io,Andr${String.fromCharCode(0xfffd)}`, { error: 'not_utf8' }],
  ])('refuses %j', (text, expected) => {
    expect(parseInviteCsv(text)).toEqual({ ok: false, ...expected });
  });

  it('reads its own template', () => {
    const parsed = csv(inviteCsvTemplate());
    expect(parsed.unknownColumns).toEqual([]);
    expect(resolve(parsed.rows)).toMatchObject([{ state: 'ready', roleName: 'ANALYST' }]);
  });
});

describe('resolveInviteRows', () => {
  it('gives a row the role and groups of the batch unless it names its own', () => {
    const rows = resolve([
      raw(' a@x.io ', { displayName: ' Ann ' }),
      raw('b@x.io', { role: 'lead dba', groups: ['support', 'SUPPORT'] }),
    ]);
    expect(rows).toMatchObject([
      {
        state: 'ready',
        email: 'a@x.io',
        displayName: 'Ann',
        roleId: 'r-analyst',
        groupIds: ['g-1'],
        groupNames: ['Billing'],
      },
      { state: 'ready', roleId: 'r-dba', roleName: 'Lead DBA', groupIds: ['g-2'] },
    ]);
  });

  it('names the problem of a row', () => {
    expect(problemOf(raw('nobody'))).toEqual(['invalid_email', undefined]);
    expect(problemOf(raw(''))).toEqual(['invalid_email', undefined]);
    expect(problemOf(raw(`${'a'.repeat(251)}@x.io`))).toEqual(['invalid_email', undefined]);
    expect(problemOf(raw('a@x.io', { displayName: 'n'.repeat(256) }))).toEqual([
      'name_too_long',
      undefined,
    ]);
    expect(problemOf(raw('a@x.io', { role: 'Boss' }))).toEqual(['unknown_role', 'Boss']);
    expect(problemOf(raw('a@x.io', { groups: ['Billing', 'X', 'Y'] }))).toEqual([
      'unknown_group',
      'X, Y',
    ]);
    expect(problemOf(raw('a@x.io', { groups: ['Billing'] }), false)).toEqual([
      'groups_not_allowed',
      undefined,
    ]);
    expect(problemOf(raw('a@x.io', { extraCells: true, role: 'Boss' }))).toEqual([
      'column_mismatch',
      undefined,
    ]);
  });

  it('accepts exactly as many groups as the server', () => {
    const many = Array.from({ length: 21 }, (_v, i) => ({ id: `g${i}`, name: `G${i}` }));
    const states = [20, 21].map((count) => {
      const row = raw('a@x.io', { groups: many.slice(0, count).map((g) => g.name) });
      const [resolved] = resolveInviteRows([row], batch, roles, many, true);
      return resolved?.state === 'invalid' ? resolved.problem : resolved?.state;
    });
    expect(states).toEqual(['ready', 'too_many_groups']);
  });

  it('shows the names as written when they are not known', () => {
    expect(resolve([raw('a@x.io', { role: 'Boss', groups: ['X'] })])[0]).toMatchObject({
      roleName: 'Boss',
      groupNames: ['X'],
    });
  });

  it('marks a repeated address in any letter case', () => {
    expect(resolve([raw('a@x.io'), raw('A@X.io')]).map((row) => row.state)).toEqual([
      'ready',
      'invalid',
    ]);
  });

  it('keeps a good row whose earlier copy has a problem', () => {
    const rows = resolve([raw('a@x.io', { role: 'Boss' }), raw('a@x.io')]);
    expect(rows.map((row) => row.state)).toEqual(['invalid', 'ready']);
  });

  it('leaves a list over the limit whole', () => {
    const text = Array.from({ length: MAX_INVITE_ROWS + 1 }, (_v, i) => `u${i}@x.io`).join('\n');
    const rows = resolve(parsePastedEmails(text));
    expect(rows.filter((row) => row.state === 'ready')).toHaveLength(101);
  });
});

describe('toBulkInviteInput', () => {
  const ready = (rows: RawInviteRow[]) =>
    resolve(rows).filter((row): row is ReadyInviteRow => row.state === 'ready');

  it('sends only what differs from the batch', () => {
    const rows = ready([
      raw('a@x.io'),
      raw('b@x.io', { displayName: 'Bob', role: 'analyst', groups: ['billing'] }),
      raw('c@x.io', { role: 'Lead DBA', groups: ['Support'] }),
    ]);
    expect(toBulkInviteInput(rows, batch)).toEqual({
      role_id: 'r-analyst',
      group_ids: ['g-1'],
      invitations: [
        { email: 'a@x.io' },
        { email: 'b@x.io', display_name: 'Bob' },
        { email: 'c@x.io', role_id: 'r-dba', group_ids: ['g-2'] },
      ],
    });
  });

  it('leaves the groups out when the batch has none', () => {
    const rows = resolveInviteRows(
      [raw('a@x.io')], { roleId: 'r-dba', groupIds: [] }, roles, [], false,
    ) as ReadyInviteRow[];
    expect(toBulkInviteInput(rows, { roleId: 'r-dba', groupIds: [] })).toEqual({
      role_id: 'r-dba',
      invitations: [{ email: 'a@x.io' }],
    });
  });
});

describe('isInviteEmail', () => {
  it('agrees with the rule of the single invite form', async () => {
    let form!: FormInstance<{ email: string }>;
    function Single() {
      [form] = Form.useForm<{ email: string }>();
      return (
        <Form form={form}>
          <Form.Item name="email" rules={[{ type: 'email' }, { max: 255 }]}>
            <Input />
          </Form.Item>
        </Form>
      );
    }
    render(<Single />);
    const samples = [
      'a@x.io', 'first.last+tag@mail.example.com', 'ann@bücher.example', 'a@[10.0.0.1]',
      'a@localhost', 'a..b@x.io', '.a@x.io', 'a@x', 'a@x.i', 'a b@x.io', 'a@@x.io', '@x.io', 'a@',
      '"a b"@x.io', `${'a'.repeat(250)}@x.io`, `${'a'.repeat(251)}@x.io`,
    ];
    for (const sample of samples) {
      let accepted = true;
      await act(async () => {
        form.setFieldsValue({ email: sample });
        await form.validateFields().catch(() => {
          accepted = false;
        });
      });
      expect([sample, isInviteEmail(sample)]).toEqual([sample, accepted]);
    }
  });
});
