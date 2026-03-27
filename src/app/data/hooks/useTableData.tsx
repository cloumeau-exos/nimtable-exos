import { useQuery } from "@tanstack/react-query"

import { loadTableData } from "@/lib/data-loader"

export function useTableData(
  catalog: string,
  namespace: string,
  table: string,
  namespaceKey?: string
) {
  const result = useQuery({
    queryKey: ["tableData", catalog, namespace, table, namespaceKey || "default"],
    queryFn: () => loadTableData(catalog, namespace, table, namespaceKey),
  })

  return result
}
