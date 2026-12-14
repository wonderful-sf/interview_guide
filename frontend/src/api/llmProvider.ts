import request from './request';
import type {
  CreateProviderRequest,
  EmbeddingConfig,
  EmbeddingConfigRequest,
  ProviderItem,
  ProviderRouting,
  ProviderTestResult,
  UpdateProviderRequest,
} from '../types/llmProvider';

const path = '/api/llm-provider';
const embeddingPath = path + '/embedding/config';

export const llmProviderApi = {
  getRouting: () => request.get<ProviderRouting>(path + '/routing'),
  saveRouting: (data: ProviderRouting) => request.put<void>(path + '/routing', data),
  list: () => request.get<ProviderItem[]>(path + '/list'),
  create: (data: CreateProviderRequest) => request.post<void>(path, data),
  update: (id: string, data: UpdateProviderRequest) => request.put<void>(path + '/' + id, data),
  delete: (id: string) => request.delete<void>(path + '/' + id),
  test: (id: string) => request.post<ProviderTestResult>(path + '/' + id + '/test'),
  setDefault: (id: string) => request.put<void>(path + '/default-provider', { defaultProvider: id }),
  getEmbedding: () => request.get<EmbeddingConfig | null>(embeddingPath),
  saveEmbedding: (data: EmbeddingConfigRequest) => request.put<void>(embeddingPath, data),
  testEmbedding: () => request.post<ProviderTestResult>(embeddingPath + '/test'),
};
