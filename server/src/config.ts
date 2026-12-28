import { join } from 'node:path';

export const databasePath = process.env.KIDSZONE_DB || join(import.meta.dir, '../data/kidszone.db');
