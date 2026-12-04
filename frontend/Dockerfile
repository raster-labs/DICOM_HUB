FROM node:22-alpine AS build
WORKDIR /app
COPY package.json package-lock.json* ./
RUN npm install
COPY . .
RUN npm run build

FROM nginx:1.27-alpine
LABEL org.opencontainers.image.source="https://github.com/raster-labs/DICOM_HUB"
LABEL org.opencontainers.image.description="Raster - DICOM Integration HUB Angular 19 Command Centre"
COPY nginx-spa.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/dicom-hub-command-centre/browser /usr/share/nginx/html
EXPOSE 80
