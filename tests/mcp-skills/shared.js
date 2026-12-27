// Stands in for the example's workspace-only @mcp-examples/shared package: the two helpers server.ts uses.
import { fileURLToPath } from 'node:url';
export const siblingPath = (base, name) => fileURLToPath(new URL(name, base));
export const parseExampleArgs = () => {
    const at = process.argv.indexOf('--port');
    return { transport: 'http', port: Number(process.argv[at + 1]) };
};
