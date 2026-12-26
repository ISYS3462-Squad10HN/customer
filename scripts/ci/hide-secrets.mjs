// Copies standard input to standard output without the temporary passwords of this run.
import { createInterface } from 'node:readline';

const passwords = Object.entries(process.env).filter(([name, value]) => name.endsWith('_PASSWORD') && value)
  .map(([, value]) => value);

for await (const line of createInterface({ input: process.stdin })) {
  const hidden = line.replace(/:\/\/[^@/ ]+@/g, '://***@').replace(/\bBasic [\w+/=-]+/g, 'Basic ***');
  console.log(passwords.reduce((text, password) => text.replaceAll(password, '***'), hidden));
}
