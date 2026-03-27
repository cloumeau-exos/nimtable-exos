import { useQueries } from "@tanstack/react-query"

import { loadNamespacesAndTables } from "@/lib/data-loader"

export interface Namespace {
  id: string
  name: string
  catalog: string
  key: string
  tableCount: number
  tables: string[]
}

export function useNamespaces(catalogs: string[]) {
  // Use useQueries to fetch namespaces for all catalogs in parallel
  const namespaceQueries = useQueries({
    queries:
      catalogs?.map((catalog) => ({
        queryKey: ["namespaces", catalog],
        queryFn: () => loadNamespacesAndTables(catalog),
        enabled: !!catalog,
      })) || [],
  })

  // Combine all namespaces data
  const allNamespaces = namespaceQueries
    .flatMap((query, index) => {
      if (!query.data) return []
      const catalog = catalogs?.[index] || ""

      const flattenNamespaces = (
        namespaces: (typeof query.data)[number][]
      ): Namespace[] => {
        return namespaces.flatMap((ns) => [
          {
            id: `${catalog}:${ns.name}`,
            name: ns.name,
            catalog,
            key: ns.key,
            tableCount: ns.tables.length,
            tables: ns.tables,
          },
          ...flattenNamespaces(ns.children),
        ])
      }

      return flattenNamespaces(query.data)
    })
    .filter(Boolean)

  return {
    namespaces: allNamespaces,
    isLoading: namespaceQueries.some((query) => query.isLoading),
    error: namespaceQueries.some((query) => query.error),
  }
}
