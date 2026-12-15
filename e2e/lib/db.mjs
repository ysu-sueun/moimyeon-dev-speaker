// Direct MySQL reads for the DB layer of every verdict. Independent of the backend: it checks what was persisted.
import mysql from 'mysql2/promise';

export class Db {
  constructor(config) {
    this.pool = mysql.createPool({ host: config.dbHost, port: config.dbPort, user: config.dbUser,
      password: config.dbPassword, database: config.dbName, connectionLimit: 3, timezone: '+09:00', dateStrings: true });
  }
  async rows(sql, params = []) { const [rows] = await this.pool.query(sql, params); return rows; }
  async one(sql, params = []) { return (await this.rows(sql, params))[0] ?? null; }
  async value(sql, params = []) { const row = await this.one(sql, params); return row ? Object.values(row)[0] : null; }
  close() { return this.pool.end(); }

  userByEmail(email) { return this.one('SELECT id,email,name,role,password_hash FROM users WHERE email=?', [email.toLowerCase()]); }
  async userId(email) { return (await this.userByEmail(email))?.id ?? null; }
}
