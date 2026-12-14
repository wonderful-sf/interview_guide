import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { Cpu, Layers, Loader2, Pencil, Plus, Radio, Trash2 } from 'lucide-react';

import { llmProviderApi } from '../api/llmProvider';
import { getErrorMessage } from '../api/request';
import Modal from '../components/Modal';
import type { EmbeddingConfig, ProviderItem, ProviderRouting } from '../types/llmProvider';

type Editor = { kind: 'chat'; provider?: ProviderItem } | { kind: 'embedding' };
type Confirmation = { kind: 'default' | 'delete'; provider: ProviderItem };
type Notice = { message: string; error: boolean };
const primaryButton = 'inline-flex min-h-11 items-center justify-center gap-2 rounded-lg bg-primary-500 px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-primary-600 disabled:opacity-50';
const secondaryButton = 'inline-flex min-h-11 items-center justify-center gap-2 rounded-lg border border-slate-200 px-3 py-2 text-sm font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:opacity-50 dark:border-slate-600 dark:text-slate-200 dark:hover:bg-slate-700';
const field = 'mt-1 min-h-11 w-full min-w-0 rounded-lg border border-slate-200 bg-white px-3 py-2 text-slate-900 focus:border-primary-500 focus:outline-none dark:border-slate-600 dark:bg-slate-900 dark:text-white';
const card = 'min-w-0 rounded-xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5 dark:border-slate-700 dark:bg-slate-800';

export default function SettingsPage() {
  const [providers, setProviders] = useState<ProviderItem[]>([]);
  const [embedding, setEmbedding] = useState<EmbeddingConfig | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [notice, setNotice] = useState<Notice | null>(null);
  const [editor, setEditor] = useState<Editor | null>(null);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
  const [pending, setPending] = useState(false);
  const [testTarget, setTestTarget] = useState<string | null>(null);
  const [routing, setRouting] = useState<ProviderRouting>({ fastChatProviderId: null, fallbackChatProviderId: null });
  const [routingError, setRoutingError] = useState('');

  const loadSettings = useCallback(async () => {
    setLoading(true);
    setLoadError('');
    try {
      const [chat, vector] = await Promise.all([llmProviderApi.list(), llmProviderApi.getEmbedding()]);
      setProviders(chat);
      setEmbedding(vector ?? null);
      try {
        setRouting(await llmProviderApi.getRouting());
        setRoutingError('');
      } catch (error) {
        setRoutingError(getErrorMessage(error));
      }
    } catch (error) {
      setLoadError(getErrorMessage(error));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => { void loadSettings(); }, [loadSettings]);

  async function testConnection(provider: ProviderItem | null) {
    setTestTarget(provider ? provider.id : 'embedding/config');
    setNotice(null);
    try {
      const result = await (provider ? llmProviderApi.test(provider.id) : llmProviderApi.testEmbedding());
      setNotice({ message: result.model + ' · ' + result.message, error: !result.success });
    } catch (error) {
      setNotice({ message: getErrorMessage(error), error: true });
    } finally {
      setTestTarget(null);
    }
  }

  async function confirmAction() {
    if (!confirmation) return;
    const { kind, provider } = confirmation;
    setPending(true);
    setNotice(null);
    try {
      if (kind === 'delete') await llmProviderApi.delete(provider.id);
      else await llmProviderApi.setDefault(provider.id);
      setConfirmation(null);
      setNotice({ message: kind === 'delete' ? '文字模型已删除' : '平台默认文字模型已更新', error: false });
      await loadSettings();
    } catch (error) {
      setConfirmation(null);
      setNotice({ message: getErrorMessage(error), error: true });
    } finally {
      setPending(false);
    }
  }

  function saveComplete(message: string) {
    setEditor(null);
    setNotice({ message, error: false });
    void loadSettings();
  }

  async function saveRouting() {
    setPending(true);
    setNotice(null);
    try {
      await llmProviderApi.saveRouting(routing);
      setNotice({ message: '模型路由已保存', error: false });
    } catch (error) {
      setNotice({ message: getErrorMessage(error), error: true });
    } finally {
      setPending(false);
    }
  }

  const busy = pending || testTarget !== null;

  return (
    <div className="mx-auto w-full min-w-0 max-w-6xl space-y-6">
      <h1 className="text-2xl font-bold text-slate-900 dark:text-white">模型供应商</h1>
      {notice && (
        <p role={notice.error ? 'alert' : 'status'} className={"rounded-lg p-3 text-sm [overflow-wrap:anywhere] " + (
          notice.error
            ? 'bg-red-50 text-red-700 dark:bg-red-900/30 dark:text-red-200'
            : 'bg-emerald-50 text-emerald-700 dark:bg-emerald-900/30 dark:text-emerald-200'
        )}>
          {notice.message}
        </p>
      )}
      {loading ? (
        <p role="status" className="flex items-center gap-2 text-sm text-slate-500">
          <Loader2 className="size-4 animate-spin" aria-hidden />加载模型配置…
        </p>
      ) : loadError ? (
        <div className={card}>
          <p role="alert" className="mb-3 text-sm text-red-600 dark:text-red-300">{loadError}</p>
          <button type="button" className={secondaryButton} onClick={() => void loadSettings()}>重新加载</button>
        </div>
      ) : (
        <>
          <section className="space-y-3" aria-labelledby="chat-models">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <h2 id="chat-models" className="flex items-center gap-2 text-lg font-semibold text-slate-900 dark:text-white">
                <Cpu className="size-5 text-primary-500" aria-hidden />文字模型
              </h2>
              <button type="button" className={primaryButton} disabled={busy} onClick={() => setEditor({ kind: 'chat' })}>
                <Plus className="size-4" aria-hidden />添加文字模型
              </button>
            </div>
            {providers.length === 0 ? (
              <p className={card + ' text-sm text-slate-500 dark:text-slate-300'}>添加第一个文字模型后，它将成为平台默认模型。</p>
            ) : (
              <div className="grid gap-3 xl:grid-cols-2">
                {providers.map(provider => (
                  <article className={card} key={provider.id}>
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <h3 className="min-w-0 font-semibold text-slate-900 [overflow-wrap:anywhere] dark:text-white">{provider.id}</h3>
                      {provider.defaultChatProvider && (
                        <span className="rounded-full bg-primary-50 px-2.5 py-1 text-xs font-medium text-primary-700 dark:bg-primary-900/40 dark:text-primary-300">
                          平台默认
                        </span>
                      )}
                    </div>
                    <ConnectionDetails config={provider} detail={['温度', provider.temperature]} />
                    <div className="mt-4 flex flex-wrap gap-2">
                      <button type="button" className={secondaryButton} disabled={busy} onClick={() => setEditor({ kind: 'chat', provider })}>
                        <Pencil className="size-4" aria-hidden />编辑
                      </button>
                      <button type="button" className={secondaryButton} disabled={busy} onClick={() => void testConnection(provider)}>
                        <Radio className="size-4" aria-hidden />{testTarget === provider.id ? '测试中…' : '测试连接'}
                      </button>
                      {!provider.defaultChatProvider && (
                        <>
                          <button type="button" className={secondaryButton} disabled={busy} onClick={() => setConfirmation({ kind: 'default', provider })}>
                            设为默认
                          </button>
                          <button type="button" className={secondaryButton} disabled={busy} onClick={() => setConfirmation({ kind: 'delete', provider })}>
                            <Trash2 className="size-4 text-red-500" aria-hidden />删除
                          </button>
                        </>
                      )}
                    </div>
                  </article>
                ))}
              </div>
            )}
          </section>

          <section className={card + ' space-y-3'} aria-labelledby="routing-models">
            <h2 id="routing-models" className="text-lg font-semibold">可选模型路由</h2>
            {routingError ? <p role="status" className="text-sm text-slate-500">路由配置暂不可用，当前默认模型仍可使用。</p> : (
              <div className="grid min-w-0 gap-3 sm:grid-cols-2">
                {(['fastChatProviderId', 'fallbackChatProviderId'] as const).map(key => (
                  <label key={key} className="min-w-0 text-sm font-medium">
                    {key === 'fastChatProviderId' ? '快速模型' : '备用模型'}
                    <select className={field} value={routing[key] ?? ''} disabled={busy}
                      onChange={event => setRouting(value => ({ ...value, [key]: event.target.value || null }))}>
                      <option value="">{key === 'fastChatProviderId' ? '沿用默认模型' : '不使用备用模型'}</option>
                      {providers.map(provider => <option key={provider.id} value={provider.id}>{provider.id} · {provider.model}</option>)}
                    </select>
                  </label>
                ))}
              </div>
            )}
            <button type="button" disabled={busy || !!routingError} className={secondaryButton} onClick={() => void saveRouting()}>
              {pending ? '保存中…' : '保存模型路由'}
            </button>
          </section>

          <section className="space-y-3" aria-labelledby="embedding-model">
            <h2 id="embedding-model" className="flex items-center gap-2 text-lg font-semibold text-slate-900 dark:text-white">
              <Layers className="size-5 text-primary-500" aria-hidden />向量模型
            </h2>
            <div className={card}>
              {embedding
                ? <ConnectionDetails config={embedding} detail={['向量维度', embedding.dimensions]} />
                : <p className="text-sm text-slate-500 dark:text-slate-300">知识库向量化和语义检索需要配置向量模型。</p>}
              <div className="mt-4 flex flex-wrap gap-2">
                <button type="button" className={embedding ? secondaryButton : primaryButton} disabled={busy} onClick={() => setEditor({ kind: 'embedding' })}>
                  <Pencil className="size-4" aria-hidden />{embedding ? '编辑向量模型' : '配置向量模型'}
                </button>
                {embedding && (
                  <button type="button" className={secondaryButton} disabled={busy} onClick={() => void testConnection(null)}>
                    <Radio className="size-4" aria-hidden />{testTarget === 'embedding/config' ? '测试中…' : '测试向量连接'}
                  </button>
                )}
              </div>
            </div>
          </section>
        </>
      )}

      {editor && <ModelEditor editor={editor} embedding={embedding} onClose={() => setEditor(null)} onSaved={saveComplete} />}
      {confirmation && (
        <Modal open title={confirmation.kind === 'delete' ? '删除文字模型' : '更换默认文字模型'} busy={pending} onClose={() => setConfirmation(null)}>
          <p className="text-sm text-slate-600 [overflow-wrap:anywhere] dark:text-slate-300">
            {confirmation.kind === 'delete'
              ? '确定删除 ' + confirmation.provider.id + '？'
              : '后续文字 AI 请求将使用 ' + confirmation.provider.id + '。'}
          </p>
          <div className="mt-5 flex flex-wrap justify-end gap-2">
            <button type="button" className={secondaryButton} disabled={pending} onClick={() => setConfirmation(null)}>取消</button>
            <button type="button" className={primaryButton} disabled={pending} onClick={() => void confirmAction()}>
              {pending ? '处理中…' : confirmation.kind === 'delete' ? '确认删除' : '确认更换'}
            </button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function ConnectionDetails({ config, detail }: { config: ProviderItem | EmbeddingConfig; detail: [string, number] }) {
  const items: [string, string | number][] = [
    ['模型名称', config.model], ['Base URL', config.baseUrl], ['API Key', config.maskedApiKey], detail,
  ];
  return (
    <dl className="mt-3 grid gap-3 text-sm sm:grid-cols-2">
      {items.map(([label, value]) => (
        <div key={label} className="min-w-0">
          <dt className="text-slate-500 dark:text-slate-400">{label}</dt>
          <dd className="text-slate-800 [overflow-wrap:anywhere] dark:text-slate-100">{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function ModelEditor({ editor, embedding, onClose, onSaved }: {
  editor: Editor;
  embedding: EmbeddingConfig | null;
  onClose: () => void;
  onSaved: (message: string) => void;
}) {
  const isEmbedding = editor.kind === 'embedding';
  const provider = editor.kind === 'chat' ? editor.provider : undefined;
  const existing = isEmbedding ? embedding : provider;
  const [id, setId] = useState(provider?.id ?? '');
  const [baseUrl, setBaseUrl] = useState(existing?.baseUrl ?? '');
  const [model, setModel] = useState(existing?.model ?? '');
  const [apiKey, setApiKey] = useState('');
  const [temperature, setTemperature] = useState(String(provider?.temperature ?? 0.2));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const affectsIndex = isEmbedding && (!embedding
    || baseUrl.trim().replace(/\/+$/, '') !== embedding.baseUrl
    || model.trim() !== embedding.model);
  const title = isEmbedding ? (embedding ? '编辑向量模型' : '配置向量模型')
    : provider ? '编辑文字模型' : '添加文字模型';

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setSaving(true);
    setError('');
    try {
      const connection = { baseUrl: baseUrl.trim(), model: model.trim(), apiKey: apiKey.trim() || undefined };
      if (isEmbedding) {
        await llmProviderApi.saveEmbedding(connection);
      } else if (provider) {
        await llmProviderApi.update(provider.id, { ...connection, temperature: Number(temperature) });
      } else {
        await llmProviderApi.create({ ...connection, id: id.trim(), apiKey: apiKey.trim(), temperature: Number(temperature) });
      }
      onSaved(isEmbedding ? '向量模型已保存' : '文字模型已保存');
    } catch (error) {
      setError(getErrorMessage(error));
    } finally {
      setSaving(false);
    }
  }

  return (
    <Modal open title={title} busy={saving} onClose={onClose}>
      <form className="space-y-4" onSubmit={save}>
        <fieldset disabled={saving} className="grid min-w-0 gap-4 text-sm font-medium text-slate-700 dark:text-slate-200">
          {!isEmbedding && (
            <label>供应商编号
              <input className={field} value={id} onChange={event => setId(event.target.value)}
                pattern={'[A-Za-z0-9_\\-]{1,64}'} maxLength={64} required disabled={!!provider}
                placeholder="例如 deepseek" />
            </label>
          )}
          <label>Base URL
            <input type="url" className={field} value={baseUrl} onChange={event => setBaseUrl(event.target.value)}
              required maxLength={1000} placeholder="https://api.example.com/v1" />
          </label>
          <label>模型名称
            <input className={field} value={model} onChange={event => setModel(event.target.value)} required maxLength={200} />
          </label>
          <label>API Key
            <input type="password" className={field} value={apiKey} onChange={event => setApiKey(event.target.value)}
              autoComplete="new-password" required={!existing} placeholder={existing ? '留空时沿用当前密钥' : undefined} />
          </label>
          {isEmbedding ? (
            <p className="text-sm font-normal text-slate-500 dark:text-slate-400">知识库使用 1024 维向量。</p>
          ) : (
            <label>温度
              <input type="number" className={field} value={temperature} onChange={event => setTemperature(event.target.value)}
                required min="0" max="2" step="any" />
            </label>
          )}
        </fieldset>
        {affectsIndex && (
          <p className="rounded-lg bg-amber-50 p-3 text-sm text-amber-900 dark:bg-amber-900/30 dark:text-amber-200">
            保存后，系统会重新生成已有知识库文档的向量。
          </p>
        )}
        {error && <p role="alert" className="text-sm text-red-600 dark:text-red-300">{error}</p>}
        <div className="flex flex-wrap justify-end gap-2">
          <button type="button" className={secondaryButton} disabled={saving} onClick={onClose}>取消</button>
          <button type="submit" className={primaryButton} disabled={saving}>
            {saving ? '保存中…' : affectsIndex ? '保存并重建向量' : '保存'}
          </button>
        </div>
      </form>
    </Modal>
  );
}
