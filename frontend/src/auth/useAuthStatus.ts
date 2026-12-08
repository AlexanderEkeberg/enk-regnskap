import { useQuery, useQueryClient } from '@tanstack/react-query'
import { authApi } from '../api/auth'
import { ApiError } from '../api/client'

export const STATUS_KEY = ['auth', 'status'] as const

/**
 * Innloggingsstatus. Spørres hvert minutt så låseskjermen kommer etter 1 time uten aktivitet
 * (statuskallet teller ikke som aktivitet på serveren).
 */
export function useAuthStatus() {
  // Ett nytt forsøk etter et sekund ved nettverks- eller serverfeil, så feilsiden kommer raskt (ikke etter ~7 s)
  return useQuery({
    queryKey: STATUS_KEY, queryFn: authApi.status, refetchInterval: 60_000, staleTime: 5_000,
    retry: (failures, error) => failures < 1 && !(error instanceof ApiError && error.status < 500),
    retryDelay: 1_000,
  })
}

export function useRefreshStatus() {
  const client = useQueryClient()
  return () => client.invalidateQueries({ queryKey: STATUS_KEY })
}
