import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { getErrorMessage } from '../api/request';
import { resumeApi, type ResumeFile } from '../api/resume';
import { ROUTES } from '../constants/routes';
import Modal from './Modal';

interface ResumeFilePickerProps {
  busy: boolean;
  onClose: () => void;
  onSend: (resumeId: number, showError: (message: string) => void) => Promise<boolean>;
}

export default function ResumeFilePicker({ busy, onClose, onSend }: ResumeFilePickerProps) {
  const [files, setFiles] = useState<ResumeFile[] | null>(null);
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [error, setError] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    resumeApi.listFiles(controller.signal).then(result => {
      if (!controller.signal.aborted) setFiles(result);
    }, reason => {
      if (!controller.signal.aborted) setError(getErrorMessage(reason));
    });
    return () => controller.abort();
  }, []);

  async function send() {
    if (selectedId === null || busy) return;
    setError('');
    if (await onSend(selectedId, setError)) onClose();
  }

  return (
    <Modal open title="选择简历文件" onClose={onClose} busy={busy}>
      <form className="grid gap-4" onSubmit={event => {
        event.preventDefault();
        void send();
      }}>
        {files === null && !error && <p role="status" className="text-sm text-slate-500">正在加载简历文件…</p>}
        {files?.length === 0 && (
          <p className="text-sm text-slate-600 dark:text-slate-300">
            简历管理中还没有文件。
            <Link className="ml-1 font-medium text-primary-700 hover:underline dark:text-primary-300" to={ROUTES.resumeUpload}>去上传简历</Link>
          </p>
        )}
        {files && files.length > 0 && (
          <fieldset disabled={busy} className="min-w-0">
            <legend className="sr-only">简历管理中上传的文件</legend>
            <div className="grid max-h-[45dvh] gap-2 overflow-y-auto p-1">
              {files.map(file => (
                <label key={file.id} className="flex min-w-0 cursor-pointer items-center gap-3 rounded-lg border border-slate-200 px-3 py-2.5 text-sm text-slate-700 has-checked:border-primary-500 dark:border-slate-600 dark:text-slate-200">
                  <input type="radio" name="resume-file" className="shrink-0 accent-primary-600"
                    checked={selectedId === file.id} onChange={() => setSelectedId(file.id)} />
                  <span className="min-w-0 [overflow-wrap:anywhere]">{file.filename}</span>
                </label>
              ))}
            </div>
          </fieldset>
        )}
        {error && <p role="alert" className="text-sm text-red-700 dark:text-red-300">{error}</p>}
        <div className="flex flex-wrap justify-end gap-2">
          <button type="button" disabled={busy} onClick={onClose}
            className="min-h-9 rounded-lg px-4 text-sm text-slate-600 hover:bg-slate-100 disabled:opacity-50 dark:text-slate-200 dark:hover:bg-slate-700">取消</button>
          <button type="submit" disabled={selectedId === null || busy}
            className="min-h-9 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700 disabled:opacity-50">{busy ? '发送中…' : '确认发送'}</button>
        </div>
      </form>
    </Modal>
  );
}
