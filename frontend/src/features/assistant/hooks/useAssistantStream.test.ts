import { describe, expect, it } from 'vitest'
import { assistantStreamUrl } from '../api/client'

describe('assistantStreamUrl', () => {
  it('builds encoded stream url with sessionId', () => {
    const url = assistantStreamUrl('支付成功但订单没生成怎么办', 'CUST-1001', '', 'sess-demo123')
    expect(url).toContain('%E6%94%AF%E4%BB%98')
    expect(url).toContain('sessionId=sess-demo123')
  })
})
