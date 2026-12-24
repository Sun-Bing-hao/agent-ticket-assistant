FROM node:20-alpine AS dev
WORKDIR /app
RUN npm config set registry https://registry.npmmirror.com
COPY package*.json ./
RUN npm ci --no-audit --no-fund
COPY . .
EXPOSE 5173
CMD ["sh", "-c", "[ -d node_modules/vite ] || npm ci --no-audit --no-fund; exec npm run dev -- --host 0.0.0.0 --port 5173"]

FROM dev AS build
ARG VITE_API_BASE_URL=http://localhost:18080
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL
RUN npm run build

FROM nginx:1.27-alpine AS prod
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
