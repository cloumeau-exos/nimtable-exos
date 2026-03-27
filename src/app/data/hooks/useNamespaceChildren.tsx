import { useQuery } from "@tanstack/react-query"

import { loadNamespaceChildren } from "@/lib/data-loader"

export function useNamespaceChildren(
  catalog: string,
  namespace?: string,
  namespaceKey?: string
) {
  return useQuery({
    queryKey: [
      "namespace-children",
      catalog,
      namespace || "root",
      namespaceKey || "default",
    ],
    queryFn: () => loadNamespaceChildren(catalog, namespace, namespaceKey),
    enabled: !!catalog,
    staleTime: 30_000,
  })
}
