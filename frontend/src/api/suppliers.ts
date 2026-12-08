import { api } from './client'
import type { RegistryEntry } from './business'

export interface Supplier {
  id: string
  name: string
  orgNumber: string | null
  email: string | null
  addressLine: string | null
  postalCode: string | null
  city: string | null
  bankAccount: string | null
  /** Kostnadskontoen som vanligvis brukes */
  costAccount: string | null
  archived: boolean
  version: number
}

export type SupplierInput = Omit<Supplier, 'id' | 'archived' | 'version'> & { version?: number }

export const supplierQueryKey = ['suppliers']

export const suppliersApi = {
  lookup: (orgNumber: string) => api<RegistryEntry>('/api/v1/suppliers/lookup', { body: { orgNumber } }),
  list: (archived = false) => api<Supplier[]>(`/api/v1/suppliers?archived=${archived}`),
  create: (body: SupplierInput) => api<Supplier>('/api/v1/suppliers', { body }),
  update: (id: string, body: SupplierInput) => api<Supplier>(`/api/v1/suppliers/${id}`, { method: 'PUT', body }),
  archive: (id: string) => api<Supplier>(`/api/v1/suppliers/${id}/archive`, { method: 'POST' }),
  restore: (id: string) => api<Supplier>(`/api/v1/suppliers/${id}/restore`, { method: 'POST' }),
}
