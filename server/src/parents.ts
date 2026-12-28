import type { Database } from 'bun:sqlite';
import { randomBytes } from 'node:crypto';
import { hash } from './store.ts';

const SESSION_LIFE = 30 * 24 * 3_600_000;
const WAITING = 5;

/** The parent login for the reports. Nothing here accepts a device token. */
export class Parents {
  private checking: Promise<unknown> = Promise.resolve();
  private waiting = 0;

  constructor(
    private readonly db: Database,
    private readonly now: () => number = Date.now,
    private readonly pause = 1000,
  ) {}

  /** Ends every session, because a parent may be changing the password to lock someone out. */
  async setPassword(password: string) {
    const password_hash = await Bun.password.hash(password);
    this.db
      .transaction(() => {
        this.db
          .query(
            'INSERT INTO parent VALUES (1, $password_hash) ON CONFLICT DO UPDATE SET password_hash = $password_hash',
          )
          .run({ password_hash });
        this.db.run('DELETE FROM sessions');
      })
      .immediate();
  }

  /**
   * Gives a session for the right password and null for a wrong one. Checks one password at a time with a pause
   * after a wrong one, so guessing is slow and cannot use up the memory. Gives 'busy' when too many are waiting.
   */
  async login(password: string): Promise<string | null | 'busy'> {
    if (this.waiting >= WAITING) return 'busy';
    this.waiting++;
    const result = this.checking.then(async () => {
      const row = this.db.query('SELECT password_hash FROM parent').get() as { password_hash: string } | null;
      if (row && password.length <= 200 && (await Bun.password.verify(password, row.password_hash))) {
        const token = this.open(row.password_hash);
        if (token) return token;
      }
      await Bun.sleep(this.pause);
      return null;
    });
    this.checking = result.catch(() => {}).finally(() => this.waiting--);
    return result;
  }

  /** Null when the password changed while the old one was being checked. */
  private open(password_hash: string): string | null {
    const token = randomBytes(32).toString('base64url');
    this.db.query('DELETE FROM sessions WHERE expires_at <= $now').run({ now: this.now() });
    const { changes } = this.db
      .query(
        `INSERT INTO sessions (token_hash, expires_at)
         SELECT $hash, $expires WHERE EXISTS (SELECT 1 FROM parent WHERE password_hash = $password_hash)`,
      )
      .run({ hash: hash(token), expires: this.now() + SESSION_LIFE, password_hash });
    return changes > 0 ? token : null;
  }

  check(token: string | null | undefined): boolean {
    if (!token) return false;
    const sql = 'SELECT 1 FROM sessions WHERE token_hash = $hash AND expires_at > $now';
    return this.db.query(sql).get({ hash: hash(token), now: this.now() }) !== null;
  }

  logout(token: string | null | undefined) {
    if (token) this.db.query('DELETE FROM sessions WHERE token_hash = $hash').run({ hash: hash(token) });
  }
}
