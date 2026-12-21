import React, { useEffect, useState } from 'react';
import { KeyRound } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { ApiError, flowtraceApi, setToken, SsoDiscoveryResponse } from '../lib/api';

export function LoginPage() {
  const { login, register } = useAuth();
  const [isRegister, setIsRegister] = useState(false);
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [fullName, setFullName] = useState('');
  const [organizationName, setOrganizationName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [ssoInfo, setSsoInfo] = useState<SsoDiscoveryResponse | null>(null);
  const [checkingSso, setCheckingSso] = useState(false);

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const ssoToken = params.get('ssoToken') ?? params.get('sso_token');
    const ssoError = params.get('ssoError') ?? params.get('sso_error');
    if (ssoError) {
      setError(ssoError);
    }
    if (ssoToken) {
      setToken(ssoToken);
      params.delete('ssoToken');
      params.delete('sso_token');
      params.delete('ssoError');
      params.delete('sso_error');
      const remaining = params.toString();
      const target = remaining ? `/?${remaining}` : '/';
      window.location.replace(target);
    }
  }, []);

  const handleDiscoverSso = async (targetEmail: string) => {
    if (!targetEmail.includes('@') || isRegister) {
      setSsoInfo(null);
      return;
    }
    setCheckingSso(true);
    try {
      const res = await flowtraceApi.discoverSso(targetEmail.trim());
      setSsoInfo(res.enabled && res.loginUrl ? res : null);
    } catch {
      setSsoInfo(null);
    } finally {
      setCheckingSso(false);
    }
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setSubmitting(true);
    try {
      if (isRegister) {
        await register(email, password, fullName, organizationName);
      } else {
        await login(email, password);
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Authentication failed');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="min-h-screen flex items-center justify-center bg-slate-950 px-4">
      <div className="w-full max-w-md bg-slate-900 border border-slate-800 rounded-xl p-8 shadow-xl">
        <div className="flex items-center gap-2.5 mb-6">
          <div className="w-8 h-8 rounded-lg bg-brand-600 flex items-center justify-center text-white font-bold">
            FT
          </div>
          <div>
            <h1 className="text-lg font-semibold text-white">FlowTrace</h1>
            <p className="text-xs text-slate-400">Distributed Transaction Observability</p>
          </div>
        </div>

        <h2 className="text-xl font-semibold text-white mb-4">
          {isRegister ? 'Create your organization' : 'Sign in to FlowTrace'}
        </h2>

        {error && (
          <div className="mb-4 p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-400 text-sm">
            {error}
          </div>
        )}

        <form onSubmit={handleSubmit} className="space-y-4">
          {isRegister && (
            <>
              <div>
                <label className="block text-xs font-medium text-slate-300 mb-1">Full Name</label>
                <input
                  type="text"
                  required
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-700 text-white text-sm"
                />
              </div>
              <div>
                <label className="block text-xs font-medium text-slate-300 mb-1">Organization Name</label>
                <input
                  type="text"
                  required
                  value={organizationName}
                  onChange={(e) => setOrganizationName(e.target.value)}
                  className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-700 text-white text-sm"
                />
              </div>
            </>
          )}

          <div>
            <div className="flex items-center justify-between mb-1">
              <label className="block text-xs font-medium text-slate-300">Work Email</label>
              {!isRegister && email.includes('@') && (
                <button
                  type="button"
                  onClick={() => void handleDiscoverSso(email)}
                  className="text-[11px] text-brand-400 hover:underline"
                >
                  {checkingSso ? 'Checking SSO...' : 'Check Enterprise SSO'}
                </button>
              )}
            </div>
            <input
              type="email"
              required
              value={email}
              onChange={(e) => {
                setEmail(e.target.value);
                if (ssoInfo) setSsoInfo(null);
              }}
              onBlur={() => void handleDiscoverSso(email)}
              className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-700 text-white text-sm"
            />
          </div>

          {!isRegister && ssoInfo?.enabled && ssoInfo.loginUrl && (
            <div className="p-3 rounded-lg bg-brand-600/15 border border-brand-500/40 space-y-2">
              <div className="text-xs text-brand-300 font-medium">
                Enterprise SSO ({ssoInfo.providerType || 'OIDC'}) detected for your domain
              </div>
              <a
                href={ssoInfo.loginUrl}
                className="w-full py-2 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium text-xs inline-flex items-center justify-center gap-2"
              >
                <KeyRound className="w-3.5 h-3.5" />
                Continue with SSO ({ssoInfo.providerType || 'SSO'})
              </a>
            </div>
          )}

          <div>
            <label className="block text-xs font-medium text-slate-300 mb-1">Password</label>
            <input
              type="password"
              required={!ssoInfo?.enabled}
              minLength={8}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              className="w-full px-3 py-2 rounded-lg bg-slate-950 border border-slate-700 text-white text-sm"
            />
          </div>

          <button
            type="submit"
            disabled={submitting}
            className="w-full py-2.5 rounded-lg bg-brand-600 hover:bg-brand-700 text-white font-medium text-sm disabled:opacity-50"
          >
            {submitting ? 'Please wait...' : isRegister ? 'Create Account' : 'Sign In'}
          </button>
        </form>

        <div className="mt-5 text-center text-xs text-slate-400">
          {isRegister ? 'Already have an account?' : 'New to FlowTrace?'}{' '}
          <button
            type="button"
            onClick={() => {
              setIsRegister(!isRegister);
              setError(null);
              setSsoInfo(null);
            }}
            className="text-brand-500 hover:underline font-medium"
          >
            {isRegister ? 'Sign in' : 'Create an organization'}
          </button>
        </div>
      </div>
    </div>
  );
}
