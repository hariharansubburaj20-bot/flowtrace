import React, { useEffect, useState } from 'react';
import { apiFetch, ApiError } from '../lib/api';
import { useAuth } from '../context/AuthContext';

interface Member {
  memberId: string;
  email: string;
  fullName: string;
  role: string;
  joinedAt: string;
}

export function TeamManagementPage() {
  const { user } = useAuth();
  const [members, setMembers] = useState<Member[]>([]);
  const [email, setEmail] = useState('');
  const [role, setRole] = useState('ENGINEER');
  const [error, setError] = useState<string | null>(null);

  const load = () => {
    if (!user) return;
    apiFetch<Member[]>(`/v1/orgs/${user.organizationId}/members`)
      .then(setMembers)
      .catch(() => setMembers([]));
  };

  useEffect(load, [user]);

  const handleAdd = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!user) return;
    setError(null);
    try {
      await apiFetch(`/v1/orgs/${user.organizationId}/members`, {
        method: 'POST',
        body: JSON.stringify({ email, role }),
      });
      setEmail('');
      load();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Failed to add member');
    }
  };

  return (
    <div className="space-y-6 max-w-4xl">
      <div>
        <h1 className="text-2xl font-semibold">Team Management &amp; RBAC</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Assign OWNER, ADMIN, ENGINEER, or QA_VIEWER roles to control tenant access.
        </p>
      </div>

      <form onSubmit={handleAdd} className="flex flex-wrap gap-3 bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl p-4">
        <input
          type="email"
          required
          placeholder="Registered user email"
          value={email}
          onChange={(e) => setEmail(e.target.value)}
          className="flex-1 min-w-[200px] px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-transparent text-sm"
        />
        <select
          value={role}
          onChange={(e) => setRole(e.target.value)}
          className="px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-700 bg-white dark:bg-slate-950 text-sm"
        >
          <option value="OWNER">OWNER</option>
          <option value="ADMIN">ADMIN</option>
          <option value="ENGINEER">ENGINEER</option>
          <option value="QA_VIEWER">QA_VIEWER</option>
        </select>
        <button type="submit" className="px-4 py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white text-sm font-medium">
          Add Member
        </button>
      </form>

      {error && <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-sm">{error}</div>}

      <div className="bg-white dark:bg-slate-900 border border-slate-200 dark:border-slate-800 rounded-xl overflow-hidden">
        <table className="w-full text-sm text-left">
          <thead className="bg-slate-50 dark:bg-slate-800/60 text-xs text-slate-500 uppercase">
            <tr>
              <th className="px-4 py-3">Member</th>
              <th className="px-4 py-3">Role</th>
              <th className="px-4 py-3">Joined</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {members.map((m) => (
              <tr key={m.memberId}>
                <td className="px-4 py-3">
                  <div className="font-medium">{m.fullName}</div>
                  <div className="text-xs text-slate-400">{m.email}</div>
                </td>
                <td className="px-4 py-3">
                  <span className="px-2 py-0.5 rounded bg-brand-600/15 text-brand-500 text-xs font-medium">{m.role}</span>
                </td>
                <td className="px-4 py-3 text-xs text-slate-400">{new Date(m.joinedAt).toLocaleDateString()}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
