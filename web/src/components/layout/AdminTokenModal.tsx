import * as React from 'react';
import { Button } from '@/components/ui/button';
import { Dialog, ModalContent } from '@/components/ui/dialog';
import { Input } from '@/components/ui/input';

export function AdminTokenModal({
  open,
  onOpenChange,
  currentToken,
  onSave,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  currentToken: string;
  onSave: (token: string) => void;
}) {
  const [value, setValue] = React.useState(currentToken);

  React.useEffect(() => {
    if (open) {
      setValue(currentToken);
    }
  }, [open, currentToken]);

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <ModalContent
        title="配置 ADMIN_TOKEN"
        description="当网关开启 shoebill.security.admin-token 时，所有 /admin/api/* 请求需携带 X-Admin-Token 请求头；未开启时留空即可内网免登。"
        className="max-w-[460px]"
      >
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            onSave(value);
            onOpenChange(false);
          }}
        >
          <div className="space-y-1.5">
            <label htmlFor="admin-token-input" className="block text-xs font-medium text-ink">
              管理员令牌（保存在当前浏览器 localStorage）
            </label>
            <Input
              id="admin-token-input"
              type="password"
              mono
              value={value}
              onChange={(e) => setValue(e.target.value)}
              placeholder="输入管理员 Token（留空表示内网免登）"
            />
          </div>
          <div className="flex items-center justify-between gap-2 pt-2">
            <Button
              variant="ghost"
              size="sm"
              onClick={() => {
                setValue('');
                onSave('');
                onOpenChange(false);
              }}
            >
              清除本地令牌
            </Button>
            <div className="flex items-center gap-2">
              <Button variant="secondary" onClick={() => onOpenChange(false)}>
                取消
              </Button>
              <Button type="submit" variant="primary">
                确认更新
              </Button>
            </div>
          </div>
        </form>
      </ModalContent>
    </Dialog>
  );
}
