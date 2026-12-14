export interface ProviderItem {
  id: string;
  baseUrl: string;
  maskedApiKey: string;
  model: string;
  temperature: number;
  defaultChatProvider: boolean;
}

export interface ProviderRouting {
  fastChatProviderId: string | null;
  fallbackChatProviderId: string | null;
}

export interface EmbeddingConfig {
  baseUrl: string;
  maskedApiKey: string;
  model: string;
  dimensions: number;
}

export interface EmbeddingConfigRequest {
  baseUrl: string;
  model: string;
  apiKey?: string;
}

export interface CreateProviderRequest {
  id: string;
  baseUrl: string;
  model: string;
  apiKey: string;
  temperature: number;
}

export type UpdateProviderRequest = Omit<CreateProviderRequest, 'id' | 'apiKey'> & { apiKey?: string };

export interface ProviderTestResult {
  success: boolean;
  message: string;
  model: string;
}
